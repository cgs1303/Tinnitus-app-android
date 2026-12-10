package cat.calmasonora

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Servei en primer pla: manté el so encès amb la pantalla apagada o amb
 * l'app en segon pla, i mostra una notificació amb el botó "Atura".
 */
class SoundService : Service() {

    @Volatile private var running = false
    private var thread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Engine.I.playing = false
            Engine.I.calOn = false
            stopEverything()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        )
        if (!running && thread?.isAlive != true) startAudio()
        return START_NOT_STICKY
    }

    private fun startAudio() {
        running = true
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CalmaSonora:audio").apply {
            setReferenceCounted(false); acquire(12 * 60 * 60 * 1000L)
        }
        thread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            val sr = Engine.SR
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(sr)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, 4096 * 8))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            val frames = 1024
            val buf = FloatArray(frames * 2)
            track.play()
            var silentBlocks = 0
            while (running) {
                Engine.I.render(buf, frames)
                track.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
                // quan ja no sona res (aturat o temporitzador acabat), deixa que s'apagui i tanca
                if (!Engine.I.playing && !Engine.I.calOn) {
                    if (++silentBlocks > 20) {
                        running = false
                        android.os.Handler(mainLooper).post {
                            // si mentrestant s'ha tornat a prémer "Engega", reprèn; si no, tanca
                            if (Engine.I.playing || Engine.I.calOn) startAudio() else stopEverything()
                        }
                    }
                } else silentBlocks = 0
            }
            track.pause(); track.flush(); track.release()
        }, "calma-audio")
        thread!!.start()
    }

    private fun stopEverything() {
        running = false
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Reproducció", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "So actiu de Calma sonora"; setShowBadge(false)
                }
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SoundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Calma sonora")
            .setContentText("Sonant. Toca per obrir.")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Atura", stop)
            .build()
    }

    companion object {
        const val CHANNEL = "playback"
        const val NOTIF_ID = 7
        const val ACTION_STOP = "cat.calmasonora.STOP"

        fun ensureRunning(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, SoundService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, SoundService::class.java).setAction(ACTION_STOP))
        }
    }
}
