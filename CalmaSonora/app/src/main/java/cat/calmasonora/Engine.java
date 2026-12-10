package cat.calmasonora;

/**
 * Motor de so: genera sorolls, tons i ambients, aplica la teràpia notch,
 * el filtre d'aguts, la panoràmica i el volum. No depèn d'Android, així que
 * es pot provar a l'ordinador.
 */
public final class Engine {
    public static final int SR = 48000;

    public static final String[] SIG_NAMES = {"Cap senyal", "Soroll rosa", "Soroll marró", "Soroll blanc",
            "To sinusoidal", "To triangular", "To quadrat", "To dent de serra"};
    public static final String[] SND_NAMES = {"Pluja", "Onades", "Vent", "Rierol", "Ventilador"};

    // ---- paràmetres (la interfície els escriu, el fil d'àudio els llegeix) ----
    /** volums en percentatge 0..100 */
    public volatile float master = 40, sigVol = 30, calVol = 15;
    public volatile float lpHz = 11000, sigHz = 1000, tf = 4000, widthOct = 1;
    /** -1 (esquerra) .. 1 (dreta) */
    public volatile float pan = 0, ear = 0;
    public volatile int sigType = 1;
    public volatile boolean notch = false, playing = false, calOn = false;
    public final float[] snd = {35, 45, 0, 0, 0};

    // ---- lectures per a la interfície ----
    public volatile float rmsL, rmsR;
    public volatile long timerEndMillis = 0;
    public volatile boolean timerFired = false;

    // ---- estat intern ----
    private static final int WHITE = 0, PINK = 1, BROWN = 2;
    // definició dels ambients: soroll, tipus de filtre, freq, Q, lfo Hz, profunditat, objectiu (0 cap, 1 guany, 2 freq)
    private static final int[] L_NOISE = {PINK, BROWN, PINK, WHITE, BROWN};
    private static final int[] L_FT = {Bq.HP, Bq.LP, Bq.BP, Bq.BP, Bq.LP};
    private static final float[] L_F = {900, 1100, 500, 2600, 380};
    private static final float[] L_Q = {.7f, .5f, 1.4f, .8f, .9f};
    private static final float[] L_LFO = {0, .09f, .06f, .7f, 0};
    private static final float[] L_DEPTH = {0, .85f, 350, .25f, 0};
    private static final int[] L_TO = {0, 1, 2, 1, 0};

    private final Noise[] lnL = new Noise[5], lnR = new Noise[5];
    private final Bq[] lbq = new Bq[5];
    private final double[] lph = new double[5];
    private final float[] lg = new float[5], lgT = new float[5];
    private final Noise[] snL = new Noise[3], snR = new Noise[3];
    private final Bq n1 = new Bq(), n2 = new Bq(), n3 = new Bq(), lp = new Bq();
    private double oscPh, calPh;
    private float sg, wet, mg, cg, gl = 1, gr = 1;
    private long frame = 0, timerEndFrame = -1, calMulUntil = -1;
    private float calMul = 1;
    private final float kSmooth = (float) (1 - Math.exp(-1.0 / (SR * 0.05)));
    private final float kSlow = (float) (1 - Math.exp(-1.0 / (SR * 0.2)));

    private final float[] ring = new float[4096];
    private int ringPos = 0;

    /** Instància única compartida per la interfície i el servei (declarada després de les taules estàtiques). */
    public static final Engine I = new Engine();

    public Engine() {
        for (int k = 0; k < 5; k++) {
            lnL[k] = new Noise(L_NOISE[k], 1234567 + k * 7919);
            lnR[k] = new Noise(L_NOISE[k], 7654321 + k * 104729);
            lbq[k] = new Bq();
            lbq[k].set(L_FT[k], L_F[k], L_Q[k], SR);
            lph[k] = k * 1.3;
        }
        for (int k = 0; k < 3; k++) {
            snL[k] = new Noise(k, 99991 + k * 31);
            snR[k] = new Noise(k, 55547 + k * 37);
        }
    }

    static float amp(float pct) { return pct <= 0 ? 0 : (pct / 100f) * (pct / 100f); }

    /** Freqüències i Q dels tres filtres notch per a una freqüència i amplada. */
    public static double[] notchDesign(double tf, double widthOct) {
        double r = Math.pow(2, widthOct / 2), lo = tf / r, hi = tf * r;
        double q = tf / (hi - lo) * 1.6;
        return new double[]{lo * Math.pow(hi / lo, .2), tf, lo * Math.pow(hi / lo, .8), q};
    }

    public void setTimer(int minutes) {
        timerFired = false;
        if (minutes <= 0) { timerEndFrame = -1; timerEndMillis = 0; return; }
        timerEndFrame = frame + (long) minutes * 60 * SR;
        timerEndMillis = System.currentTimeMillis() + minutes * 60000L;
    }

    /** Reprodueix el to de calibratge multiplicat per k (½ o 2) durant 1,5 s. */
    public void compare(float k) { calMul = k; calMulUntil = frame + (long) (1.5 * SR); }

    /** Omple out amb frames de mostres estèreo intercalades (L,R,L,R...). */
    public void render(float[] out, int frames) {
        double sumL = 0, sumR = 0;
        int i = 0;
        while (i < frames) {
            int n = Math.min(32, frames - i);
            // ---- actualització per blocs ----
            for (int k = 0; k < 5; k++) {
                if (L_TO[k] == 2) {
                    double f = L_F[k] + L_DEPTH[k] * Math.sin(lph[k]);
                    lbq[k].set(L_FT[k], f, L_Q[k], SR);
                }
            }
            double[] nd = notchDesign(tf, widthOct);
            n1.set(Bq.NOTCH, nd[0], nd[3], SR);
            n2.set(Bq.NOTCH, nd[1], nd[3], SR);
            n3.set(Bq.NOTCH, nd[2], nd[3], SR);
            lp.set(Bq.LP, lpHz, 0.707, SR);
            float fade = 1;
            if (timerEndFrame >= 0) {
                long left = timerEndFrame - frame;
                fade = Math.max(0, Math.min(1, left / (30f * SR)));
                if (left <= 0) { playing = false; timerEndFrame = -1; timerEndMillis = 0; timerFired = true; }
            }
            boolean tone = sigType >= 4;
            float sgT = sigType == 0 ? 0 : amp(sigVol) * (tone ? .25f : 1);
            float wetT = notch ? 1 : 0;
            float mgT = (playing && !calOn) ? amp(master) * fade : 0;
            float cgT = calOn ? amp(calVol) * .3f : 0;
            float glT = pan > 0 ? 1 - pan : 1, grT = pan < 0 ? 1 + pan : 1;
            double ca = (ear + 1) * Math.PI / 4;
            float cpl = (float) Math.min(1, Math.cos(ca) * Math.sqrt(2)), cpr = (float) Math.min(1, Math.sin(ca) * Math.sqrt(2));
            if (calMulUntil >= 0 && frame >= calMulUntil) { calMul = 1; calMulUntil = -1; }
            double calInc = 2 * Math.PI * Math.min(tf * calMul, SR * 0.45) / SR;
            double oscDt = Math.min(sigHz, SR * 0.45) / SR;
            int sk = sigType == 1 ? PINK : sigType == 2 ? BROWN : WHITE;
            for (int k = 0; k < 5; k++) lgT[k] = amp(snd[k]) * 1.4f;

            // ---- mostra a mostra ----
            for (int j = 0; j < n; j++, i++) {
                float bl = 1e-18f, br = 1e-18f;
                for (int k = 0; k < 5; k++) {
                    lg[k] += (lgT[k] - lg[k]) * kSlow;
                    float l = lnL[k].next(), r = lnR[k].next();
                    if (lg[k] < 1e-6f) continue;
                    float mod = 1;
                    if (L_TO[k] == 1) mod = (float) (1 - L_DEPTH[k] / 2 + L_DEPTH[k] / 2 * Math.sin(lph[k]));
                    float g = lg[k] * mod;
                    bl += lbq[k].l(l) * g;
                    br += lbq[k].r(r) * g;
                }
                for (int k = 0; k < 5; k++) if (L_LFO[k] > 0) lph[k] += 2 * Math.PI * L_LFO[k] / SR;
                // generador de senyal
                sg += (sgT - sg) * kSmooth;
                if (tone) {
                    double p = oscPh;
                    float v;
                    switch (sigType) {
                        case 4: v = (float) Math.sin(2 * Math.PI * p); break;
                        case 5: v = (float) (4 * Math.abs(p - .5) - 1); break;
                        case 6: v = (p < .5 ? 1f : -1f) + blep(p, oscDt) - blep((p + .5) % 1, oscDt); break;
                        default: v = (float) (2 * p - 1) - blep(p, oscDt);
                    }
                    oscPh += oscDt; if (oscPh >= 1) oscPh -= 1;
                    bl += v * sg; br += v * sg;
                } else if (sigType != 0 || sg > 1e-6f) {
                    bl += snL[sk].next() * sg; br += snR[sk].next() * sg;
                }
                // notch (mescla seca / humida suavitzada)
                wet += (wetT - wet) * kSmooth;
                float wl = n3.l(n2.l(n1.l(bl))), wr = n3.r(n2.r(n1.r(br)));
                float xl = wl * wet + bl * (1 - wet), xr = wr * wet + br * (1 - wet);
                xl = lp.l(xl); xr = lp.r(xr);
                gl += (glT - gl) * kSmooth; gr += (grT - gr) * kSmooth;
                mg += (mgT - mg) * kSmooth;
                float ol = xl * gl * mg, or = xr * gr * mg;
                // to de calibratge (sense notch)
                cg += (cgT - cg) * kSmooth;
                if (cg > 1e-7f) {
                    float s = (float) Math.sin(calPh) * cg;
                    ol += s * cpl; or += s * cpr;
                }
                calPh += calInc; if (calPh > 2 * Math.PI) calPh -= 2 * Math.PI;
                ol = Math.max(-1, Math.min(1, ol)); or = Math.max(-1, Math.min(1, or));
                out[2 * i] = ol; out[2 * i + 1] = or;
                sumL += ol * ol; sumR += or * or;
                frame++;
            }
            for (int k = 0; k < 5; k++) if (lph[k] > 2 * Math.PI) lph[k] -= 2 * Math.PI;
        }
        rmsL = (float) Math.sqrt(sumL / frames);
        rmsR = (float) Math.sqrt(sumR / frames);
        synchronized (ring) {
            for (int f = 0; f < frames; f++) {
                ring[ringPos] = (out[2 * f] + out[2 * f + 1]) * .5f;
                ringPos = (ringPos + 1) & (ring.length - 1);
            }
        }
    }

    private static float blep(double t, double dt) {
        if (t < dt) { t /= dt; return (float) (t + t - t * t - 1); }
        if (t > 1 - dt) { t = (t - 1) / dt; return (float) (t * t + t + t + 1); }
        return 0;
    }

    /** Espectre de les últimes 2048 mostres, en dB, nb = 1024 bandes (0..SR/2). */
    public void spectrum(float[] db) {
        final int N = 2048;
        double[] re = new double[N], im = new double[N];
        synchronized (ring) {
            for (int k = 0; k < N; k++) re[k] = ring[(ringPos - N + k) & (ring.length - 1)];
        }
        double wsum = 0;
        for (int k = 0; k < N; k++) { double w = .5 - .5 * Math.cos(2 * Math.PI * k / (N - 1)); re[k] *= w; wsum += w; }
        fft(re, im);
        for (int k = 0; k < Math.min(db.length, N / 2); k++) {
            double m = Math.hypot(re[k], im[k]) * 2 / wsum;
            db[k] = (float) (20 * Math.log10(m + 1e-12));
        }
    }

    private static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) { double t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double a = -2 * Math.PI / len, wr = Math.cos(a), wi = Math.sin(a);
            for (int i = 0; i < n; i += len) {
                double cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int p = i + k, q = p + len / 2;
                    double tr = re[q] * cr - im[q] * ci, ti = re[q] * ci + im[q] * cr;
                    re[q] = re[p] - tr; im[q] = im[p] - ti; re[p] += tr; im[p] += ti;
                    double ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr;
                }
            }
        }
    }

    /** Resposta en dB del filtre d'aguts i (si està actiu) del notch, per dibuixar-la. */
    public float[] response(float[] freqs) {
        Bq a = new Bq(), b = new Bq(), c = new Bq(), d = new Bq();
        a.set(Bq.LP, lpHz, .707, SR);
        double[] nd = notchDesign(tf, widthOct);
        b.set(Bq.NOTCH, nd[0], nd[3], SR); c.set(Bq.NOTCH, nd[1], nd[3], SR); d.set(Bq.NOTCH, nd[2], nd[3], SR);
        float[] out = new float[freqs.length];
        for (int k = 0; k < freqs.length; k++) {
            double m = a.mag(freqs[k], SR);
            if (notch) m *= b.mag(freqs[k], SR) * c.mag(freqs[k], SR) * d.mag(freqs[k], SR);
            out[k] = (float) (20 * Math.log10(m + 1e-9));
        }
        return out;
    }

    // ---------------------------------------------------------------
    static final class Noise {
        final int kind; int s;
        float b0, b1, b2, b3, b4, b5, b6, last;
        Noise(int kind, int seed) { this.kind = kind; this.s = seed == 0 ? 1 : seed; }
        float next() {
            s ^= s << 13; s ^= s >>> 17; s ^= s << 5;
            float w = s * (1f / 2147483648f);
            switch (kind) {
                case WHITE: return w * .5f;
                case PINK: {
                    b0 = .99886f * b0 + w * .0555179f; b1 = .99332f * b1 + w * .0750759f;
                    b2 = .969f * b2 + w * .153852f; b3 = .8665f * b3 + w * .3104856f;
                    b4 = .55f * b4 + w * .5329522f; b5 = -.7616f * b5 - w * .016898f;
                    float o = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * .5362f) * .11f;
                    b6 = w * .115926f; return o;
                }
                default: last = (last + .02f * w) / 1.02f; return last * 3.5f;
            }
        }
    }

    /** Biquad RBJ estèreo. */
    static final class Bq {
        static final int LP = 0, HP = 1, BP = 2, NOTCH = 3;
        float b0 = 1, b1, b2, a1, a2;
        float x1l, x2l, y1l, y2l, x1r, x2r, y1r, y2r;
        void set(int type, double f, double q, double sr) {
            f = Math.max(10, Math.min(f, sr * .45));
            double w = 2 * Math.PI * f / sr, cs = Math.cos(w), sn = Math.sin(w), al = sn / (2 * q);
            double B0, B1, B2;
            switch (type) {
                case LP: B0 = (1 - cs) / 2; B1 = 1 - cs; B2 = B0; break;
                case HP: B0 = (1 + cs) / 2; B1 = -(1 + cs); B2 = B0; break;
                case BP: B0 = al; B1 = 0; B2 = -al; break;
                default: B0 = 1; B1 = -2 * cs; B2 = 1;
            }
            double A0 = 1 + al;
            b0 = (float) (B0 / A0); b1 = (float) (B1 / A0); b2 = (float) (B2 / A0);
            a1 = (float) (-2 * cs / A0); a2 = (float) ((1 - al) / A0);
        }
        float l(float x) { float y = b0 * x + b1 * x1l + b2 * x2l - a1 * y1l - a2 * y2l; x2l = x1l; x1l = x; y2l = y1l; y1l = y; return y; }
        float r(float x) { float y = b0 * x + b1 * x1r + b2 * x2r - a1 * y1r - a2 * y2r; x2r = x1r; x1r = x; y2r = y1r; y1r = y; return y; }
        double mag(double f, double sr) {
            double w = 2 * Math.PI * f / sr, c1 = Math.cos(w), s1 = Math.sin(w), c2 = Math.cos(2 * w), s2 = Math.sin(2 * w);
            double nr = b0 + b1 * c1 + b2 * c2, ni = -(b1 * s1 + b2 * s2);
            double dr = 1 + a1 * c1 + a2 * c2, di = -(a1 * s1 + a2 * s2);
            return Math.sqrt((nr * nr + ni * ni) / (dr * dr + di * di));
        }
    }
}
