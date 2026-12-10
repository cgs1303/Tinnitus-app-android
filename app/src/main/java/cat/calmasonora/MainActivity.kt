@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package cat.calmasonora

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// ---------------- colors ----------------
data class Pal(
    val bg: Color, val panel: Color, val line: Color, val track: Color,
    val ink: Color, val mute: Color, val acc: Color, val hot: Color
)

private val Dark = Pal(
    Color(0xFF0B1416), Color(0xFF13201F), Color(0xFF22332F), Color(0xFF24383A),
    Color(0xFFE6F2EF), Color(0xFF93AAA4), Color(0xFF5FD3B8), Color(0xFFFF8A65)
)
private val Light = Pal(
    Color(0xFFFFFFFF), Color(0xFFEEF5F2), Color(0xFFCFE0DA), Color(0xFFD5E4DF),
    Color(0xFF0F1E1B), Color(0xFF4D625D), Color(0xFF0F8F78), Color(0xFFD9482B)
)
val LocalPal = staticCompositionLocalOf { Dark }

// ---------------- helpers ----------------
private const val FMIN = 125f
private const val FMAX = 16000f
private const val LPMIN = 400f
private const val LPMAX = 20000f
private val CA: Locale = Locale.forLanguageTag("ca")

fun logMap(v: Float, a: Float, b: Float) = a * (b / a).pow(v)
fun logInv(f: Float, a: Float, b: Float) = (ln(f / a) / ln(b / a)).coerceIn(0f, 1f)
fun fmtHz(f: Float): String =
    if (f >= 1000) String.format(CA, if (f >= 10000) "%.1f kHz" else "%.2f kHz", f / 1000) else "${f.roundToInt()} Hz"
fun fmtHzBig(f: Float): String = String.format(CA, "%,d Hz", f.roundToInt())

// ---------------- preferences ----------------
object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("calma", Context.MODE_PRIVATE)
    var calibrated = false
    fun load(c: Context) {
        val p = p(c); val e = Engine.I
        e.master = p.getFloat("master", 40f); e.lpHz = p.getFloat("lpHz", 11000f); e.pan = p.getFloat("pan", 0f)
        e.sigType = p.getInt("sigType", 1); e.sigVol = p.getFloat("sigVol", 30f); e.sigHz = p.getFloat("sigHz", 1000f)
        e.notch = p.getBoolean("notch", false); e.widthOct = p.getFloat("width", 1f); e.tf = p.getFloat("tf", 4000f)
        e.calVol = p.getFloat("calVol", 15f); e.ear = p.getFloat("ear", 0f)
        val def = floatArrayOf(35f, 45f, 0f, 0f, 0f)
        for (k in 0 until 5) e.snd[k] = p.getFloat("snd$k", def[k])
        calibrated = p.getBoolean("calibrated", false)
    }
    fun save(c: Context) {
        val e = Engine.I
        p(c).edit().apply {
            putFloat("master", e.master); putFloat("lpHz", e.lpHz); putFloat("pan", e.pan)
            putInt("sigType", e.sigType); putFloat("sigVol", e.sigVol); putFloat("sigHz", e.sigHz)
            putBoolean("notch", e.notch); putFloat("width", e.widthOct); putFloat("tf", e.tf)
            putFloat("calVol", e.calVol); putFloat("ear", e.ear); putBoolean("calibrated", calibrated)
            for (k in 0 until 5) putFloat("snd$k", e.snd[k])
        }.apply()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.load(this)
        enableEdgeToEdge()
        setContent {
            val pal = if (isSystemInDarkTheme()) Dark else Light
            CompositionLocalProvider(LocalPal provides pal) {
                MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) { App() }
            }
        }
    }
}

// ---------------- app ----------------
@Composable
fun App() {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    val e = Engine.I
    var version by remember { mutableIntStateOf(0) }      // goes up on every change made in the UI
    var frame by remember { mutableIntStateOf(0) }        // goes up on every animation frame
    var tab by remember { mutableIntStateOf(1) }
    var timerMin by remember { mutableIntStateOf(0) }
    var timerMsg by remember { mutableStateOf("Sense temporitzador.") }
    val changed: () -> Unit = { version++; Prefs.save(ctx) }

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun askNotif() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    LaunchedEffect(Unit) {
        var wasPlaying = e.playing
        while (true) {
            if (e.playing || e.calOn) withFrameNanos { } else delay(250)
            frame++
            if (e.timerFired) {
                e.timerFired = false; timerMin = 0; timerMsg = "Temporitzador acabat."
            }
            if (wasPlaying != e.playing) { wasPlaying = e.playing; version++ }
        }
    }

    fun play() {
        askNotif()
        e.playing = true
        if (timerMin > 0) e.setTimer(timerMin)
        SoundService.ensureRunning(ctx); version++
    }
    fun stop() { e.playing = false; e.calOn = false; version++ }
    fun toggleCal() {
        e.calOn = !e.calOn
        if (e.calOn) SoundService.ensureRunning(ctx)
        version++
    }

    Scaffold(
        containerColor = pal.bg,
        bottomBar = {
            NavigationBar(containerColor = pal.bg, tonalElevation = 0.dp) {
                val items = listOf(
                    Triple("Sons", Icons.Filled.Waves, 0), Triple("Mescla", Icons.Filled.Tune, 1),
                    Triple("Calibrar", Icons.Filled.Hearing, 2), Triple("Info", Icons.Filled.Info, 3)
                )
                items.forEach { (label, icon, i) ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { if (i != 2 && e.calOn) toggleCal(); tab = i },
                        icon = { Icon(icon, contentDescription = null) },
                        label = { Text(label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = pal.acc, selectedTextColor = pal.acc,
                            unselectedIconColor = pal.mute, unselectedTextColor = pal.mute,
                            indicatorColor = pal.panel
                        )
                    )
                }
            }
        }
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            version // subscribe to changes
            Header(e.playing) { if (e.playing) stop() else play() }
            Scope(frame, version)
            when (tab) {
                0 -> SoundsTab(changed)
                1 -> MixTab(changed, timerMin, timerMsg) { m ->
                    timerMin = m
                    e.setTimer(if (e.playing) m else 0)
                    timerMsg = if (m == 0) "Sense temporitzador." else
                        "El so s'apagarà a poc a poc " + if (e.playing)
                            "a les " + DateFormat.getTimeInstance(DateFormat.SHORT, CA).format(Date(e.timerEndMillis)) + "."
                        else "$m minuts després d'engegar-lo."
                    version++
                }
                2 -> CalTab(changed, ::toggleCal)
                else -> InfoTab()
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
fun Header(playing: Boolean, onToggle: () -> Unit) {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(pal.panel), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.GraphicEq, null, tint = pal.acc)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text("Calma sonora", color = pal.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text("Emmascarament del tinnitus", color = pal.mute, fontSize = 13.sp)
        }
        Button(
            onClick = onToggle, shape = CircleShape, modifier = Modifier.height(48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = if (playing) pal.hot else pal.acc, contentColor = pal.bg)
        ) {
            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null)
            Spacer(Modifier.width(6.dp)); Text(if (playing) "Atura" else "Engega", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun Panel(title: String? = null, sub: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val pal = LocalPal.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(pal.panel)
            .border(1.dp, pal.line, RoundedCornerShape(18.dp)).padding(16.dp)
    ) {
        if (title != null) Text(title, color = pal.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        if (sub != null) Text(sub, color = pal.mute, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
        content()
    }
}

// ---------------- spectrum and meters ----------------
@Composable
fun Scope(frame: Int, version: Int) {
    val pal = LocalPal.current
    val e = Engine.I
    val spec = remember { FloatArray(1024) }
    val freqs = remember { FloatArray(160) { 40f * (20000f / 40f).pow(it / 159f) } }
    Panel {
        Row(Modifier.fillMaxWidth()) {
            Text(
                "Espectre · " + when { e.calOn -> "to de calibratge"; e.playing -> if (e.notch) "sonant · notch actiu" else "sonant"; else -> "aturat" },
                color = pal.mute, fontSize = 13.sp, modifier = Modifier.weight(1f)
            )
            Text("Tinnitus: " + fmtHzBig(e.tf), color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Canvas(Modifier.fillMaxWidth().height(200.dp).padding(top = 8.dp)) {
            frame; version
            val W = size.width; val bot = 20.dp.toPx(); val ph = size.height - bot
            val l0 = ln(40f); val l1 = ln(20000f)
            fun xf(f: Float) = W * (ln(f) - l0) / (l1 - l0)
            val paint = android.graphics.Paint().apply {
                color = pal.mute.toArgb(); textSize = 11.sp.toPx(); textAlign = android.graphics.Paint.Align.CENTER; isAntiAlias = true
            }
            val ticks = if (W < 520.dp.toPx()) listOf(100f, 1000f, 10000f) else listOf(50f, 100f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
            ticks.forEach { f ->
                val x = xf(f)
                drawLine(pal.line, Offset(x, 0f), Offset(x, ph), 1f)
                drawContext.canvas.nativeCanvas.drawText(if (f >= 1000) "${(f / 1000).roundToInt()}k" else "${f.roundToInt()}", x, size.height - 4f, paint)
            }
            // tinnitus band
            val r = 2f.pow(e.widthOct / 2)
            val x0 = xf(e.tf / r); val x1 = xf(e.tf * r)
            drawRect(pal.hot.copy(alpha = if (e.notch) .18f else .08f), Offset(x0, 0f), Size(x1 - x0, ph))
            drawLine(pal.hot, Offset(xf(e.tf), 0f), Offset(xf(e.tf), ph), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
            // live spectrum
            if (e.playing || e.calOn) {
                e.spectrum(spec)
                val p = Path().apply {
                    moveTo(0f, ph)
                    var px = 0f
                    while (px <= W) {
                        val f = 40f * (20000f / 40f).pow(px / W)
                        val i = min(1023, (f / (Engine.SR / 2f) * 1024).roundToInt())
                        val db = spec[i].coerceIn(-110f, -20f)
                        lineTo(px, ph * (1 - (db + 110) / 90)); px += 4f
                    }
                    lineTo(W, ph); close()
                }
                drawPath(p, pal.acc.copy(alpha = .35f))
            }
            // filter curve
            val resp = e.response(freqs)
            val c = Path()
            resp.forEachIndexed { i, db ->
                val y = ph * .12f + ph * .8f * (-max(-40f, db) / 40f)
                val x = W * i / (freqs.size - 1)
                if (i == 0) c.moveTo(x, y) else c.lineTo(x, y)
            }
            drawPath(c, pal.acc, style = Stroke(width = 2.5.dp.toPx()))
        }
        // meters
        fun pct(v: Float) = ((20 * log10(v + 1e-9f) + 60) / 60).coerceIn(0f, 1f)
        val on = e.playing || e.calOn
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Meter("E", if (on) pct(e.rmsL) else 0f, Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            Meter("D", if (on) pct(e.rmsR) else 0f, Modifier.weight(1f))
            val db = 20 * log10(max(e.rmsL, e.rmsR) + 1e-9f)
            Text(
                if (!on || db < -80) "−∞ dB" else "${db.roundToInt()} dBFS".replace("-", "−"),
                color = pal.ink, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp).widthIn(min = 64.dp)
            )
        }
    }
}

@Composable
fun Meter(label: String, v: Float, modifier: Modifier) {
    val pal = LocalPal.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = pal.mute, fontSize = 13.sp, modifier = Modifier.padding(end = 6.dp))
        Box(Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(pal.track)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(v).background(Brush.horizontalGradient(listOf(pal.acc, pal.acc, pal.hot))))
        }
    }
}

// ---------------- controls ----------------
@Composable
fun ParamRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, onChange: (Float) -> Unit) {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = pal.ink, fontSize = 15.sp, modifier = Modifier.width(96.dp))
        Slider(
            value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(thumbColor = pal.acc, activeTrackColor = pal.acc, inactiveTrackColor = pal.track)
        )
        Text(shown, color = pal.acc, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(76.dp).padding(start = 8.dp), maxLines = 1)
    }
}

@Composable
fun Chips(options: List<Pair<String, Boolean>>, onClick: (Int) -> Unit) {
    val pal = LocalPal.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(vertical = 6.dp)) {
        options.forEachIndexed { i, (label, on) ->
            Box(
                Modifier.heightIn(min = 44.dp).clip(CircleShape).background(if (on) pal.acc else pal.bg)
                    .border(BorderStroke(1.dp, if (on) pal.acc else pal.line), CircleShape)
                    .clickable { onClick(i) }.padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center
            ) { Text(label, color = if (on) pal.bg else pal.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
        }
    }
}

@Composable
fun Note(t: String) = Text(t, color = LocalPal.current.mute, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))

// ---------------- tabs ----------------
@Composable
fun MixTab(changed: () -> Unit, timerMin: Int, timerMsg: String, setTimer: (Int) -> Unit) {
    val pal = LocalPal.current
    val e = Engine.I
    Panel("Sortida", "El volum ideal és just per sota del tinnitus: el xiulet s'ha de continuar sentint una mica.") {
        ParamRow("Volum", e.master, 0f..100f, "${e.master.roundToInt()}%") { e.master = it; changed() }
        ParamRow("Filtre agut", logInv(e.lpHz, LPMIN, LPMAX), 0f..1f, fmtHz(e.lpHz)) { e.lpHz = logMap(it, LPMIN, LPMAX); changed() }
        ParamRow("Panoràmica", e.pan, -1f..1f,
            if (kotlin.math.abs(e.pan) < .02f) "centre" else (if (e.pan < 0) "E " else "D ") + (kotlin.math.abs(e.pan) * 100).roundToInt()
        ) { e.pan = if (kotlin.math.abs(it) < .02f) 0f else it; changed() }
        Text("Temporitzador de son", color = pal.ink, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))
        val opts = listOf(0, 15, 30, 60)
        Chips(opts.map { (if (it == 0) "Cap" else "$it min") to (it == timerMin) }) { setTimer(opts[it]) }
        Note(timerMsg)
    }
    Panel("Generador de senyal", "Un soroll o un to continu, independent dels ambients.") {
        var open by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().height(50.dp),
                border = BorderStroke(1.dp, pal.line), shape = RoundedCornerShape(12.dp)) {
                Text(Engine.SIG_NAMES[e.sigType], color = pal.ink, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.ArrowDropDown, null, tint = pal.acc)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                Engine.SIG_NAMES.forEachIndexed { i, name ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { e.sigType = i; open = false; changed() })
                }
            }
        }
        ParamRow("Nivell", e.sigVol, 0f..100f, "${e.sigVol.roundToInt()}%") { e.sigVol = it; changed() }
        if (e.sigType >= 4)
            ParamRow("Freqüència", logInv(e.sigHz, FMIN, FMAX), 0f..1f, fmtHz(e.sigHz)) { e.sigHz = logMap(it, FMIN, FMAX); changed() }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Teràpia notch (forat al tinnitus)", color = pal.ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Switch(checked = e.notch, onCheckedChange = { e.notch = it; changed() },
                colors = SwitchDefaults.colors(checkedTrackColor = pal.acc, checkedThumbColor = pal.bg))
        }
        val widths = listOf(.5f to "½ octava", 1f to "1 octava", 1.5f to "1,5 octaves")
        Chips(widths.map { it.second to (it.first == e.widthOct) }) { e.widthOct = widths[it].first; changed() }
        Note("El notch treu del so una banda al voltant de la freqüència calibrada. Afecta el generador i els ambients.")
    }
}

@Composable
fun SoundsTab(changed: () -> Unit) {
    val e = Engine.I
    Panel("Ambients", "Capes sintetitzades al moment, sense gravacions. Barreja-les com vulguis.") {
        Engine.SND_NAMES.forEachIndexed { k, name ->
            ParamRow(name, e.snd[k], 0f..100f, "${e.snd[k].roundToInt()}%") { e.snd[k] = it; changed() }
        }
        val presets = listOf(
            "Dormir" to floatArrayOf(35f, 45f, 0f, 0f, 30f), "Concentració" to floatArrayOf(0f, 0f, 0f, 20f, 50f),
            "Mar" to floatArrayOf(0f, 70f, 25f, 0f, 0f), "Silenci" to floatArrayOf(0f, 0f, 0f, 0f, 0f)
        )
        Chips(presets.map { it.first to false }) { i -> presets[i].second.copyInto(e.snd); changed() }
    }
}

@Composable
fun CalTab(changed: () -> Unit, toggleCal: () -> Unit) {
    val pal = LocalPal.current
    val e = Engine.I
    var saved by remember { mutableStateOf(false) }
    Panel("Troba la teva freqüència") {
        Text(fmtHzBig(e.tf), color = pal.hot, fontSize = 52.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp))
        Text(
            when { saved -> "Desat. El notch ja està actiu a aquesta freqüència."
                   Prefs.calibrated -> "Freqüència desada."
                   else -> "Exemple inicial. Ajusta'l al teu xiulet." },
            color = pal.mute, fontSize = 14.sp
        )
        ParamRow("To", logInv(e.tf, FMIN, FMAX), 0f..1f, fmtHz(e.tf)) { e.tf = logMap(it, FMIN, FMAX); changed() }
        ParamRow("Volum to", e.calVol, 0f..100f, "${e.calVol.roundToInt()}%") { e.calVol = it; changed() }
        val ears = listOf(-1f to "Esquerra", 0f to "Totes dues", 1f to "Dreta")
        Chips(ears.map { it.second to (it.first == e.ear) }) { e.ear = ears[it].first; changed() }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = toggleCal, colors = ButtonDefaults.buttonColors(containerColor = pal.acc, contentColor = pal.bg)) {
                Text(if (e.calOn) "Atura el to" else "Escolta el to")
            }
            OutlinedButton(onClick = { e.tf = max(FMIN, e.tf / 1.02f); changed() }) { Text("− 2%", color = pal.acc) }
            OutlinedButton(onClick = { e.tf = min(FMAX, e.tf * 1.02f); changed() }) { Text("+ 2%", color = pal.acc) }
            OutlinedButton(onClick = { if (!e.calOn) toggleCal(); e.compare(.5f) }) { Text("Compara ½×", color = pal.acc) }
            OutlinedButton(onClick = { if (!e.calOn) toggleCal(); e.compare(2f) }) { Text("Compara 2×", color = pal.acc) }
            OutlinedButton(onClick = {
                e.notch = true; Prefs.calibrated = true; saved = true
                if (e.calOn) toggleCal()
                changed()
            }, border = BorderStroke(1.dp, pal.hot)) { Text("Desa i activa notch", color = pal.hot) }
        }
    }
    Panel("Com fer-ho") {
        listOf(
            "Fes-ho en silenci i comença amb el volum del to baix.",
            "Engega el to i mou el lliscador fins que soni com el teu xiulet. Afina amb ±2%.",
            "Comprova l'octava: sovint es confon amb la meitat o el doble. Tria la que s'assembli més.",
            "Si el sents més en una orella, prova-ho només en aquella.",
            "Desa-ho: el notch es posa a aquesta freqüència i queda recordat.",
            "Repeteix-ho uns quants dies; el to percebut pot variar."
        ).forEachIndexed { i, s -> Text("${i + 1}. $s", color = pal.mute, fontSize = 15.sp, modifier = Modifier.padding(vertical = 3.dp)) }
    }
}

@Composable
fun InfoTab() {
    val pal = LocalPal.current
    @Composable fun P(t: String) = Text(t, color = pal.ink, fontSize = 15.sp, modifier = Modifier.padding(vertical = 4.dp))
    Panel("Què fa cada eina") {
        P("Emmascarament: un soroll de fons suau (rosa o marró són els més agradables) fa que el xiulet destaqui menys i ajuda a dormir o concentrar-se.")
        P("Teràpia notch: s'escolta so amb una banda retallada al voltant de la freqüència del tinnitus. Hi ha estudis amb resultats prometedors però desiguals; no és una cura garantida.")
        P("Filtre i panoràmica: suavitzen els aguts i desplacen el so cap a l'orella que més ho necessita.")
        P("El so continua amb la pantalla apagada. Atura'l des de l'app o des de la notificació.")
    }
    Panel("Seguretat") {
        P("Fes servir volums baixos i fes pauses. Un so massa fort pot empitjorar l'oïda i el tinnitus.")
        P("Aquesta app no és un dispositiu mèdic. Consulta un otorino o audiòleg, i ves a urgències si el tinnitus apareix de cop amb pèrdua d'audició, si és nou i en una sola orella, o si batega amb el pols.")
    }
}
