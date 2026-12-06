package systems.victis.dashcam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import android.view.Surface
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Owns the camera while recording, so recording carries on with the screen off or another app open.
 * Android requires a notification the whole time; it has Save and Stop buttons.
 */
class DashcamService : Service(), Recorder.Listener, SensorEventListener {

    /** What the screen shows. Changed on the main thread only. */
    object State {
        var recording = false
        var startedAt = 0L
        var saving = false
        var lastSaved: String? = null
        var error: String? = null
        var width = 0
        var height = 0
        val listeners = CopyOnWriteArraySet<() -> Unit>()
        fun changed() = listeners.forEach { it() }
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var settings: Settings
    private lateinit var store: ClipStore
    private lateinit var saver: Saver
    private var recorder: Recorder? = null
    private var wake: PowerManager.WakeLock? = null
    private var lastBumpMs = 0L
    private var bumpG = Float.MAX_VALUE

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        store = ClipStore(filesDir)
        saver = Saver(store) { clip -> main.post { onClipSaved(clip) } }
        channels()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SAVE -> if (recorder != null) save("Saved by you") else stopSelf()
            ACTION_STOP -> stopRecording()
            else -> startRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        if (recorder != null) return
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTE_REC, recordingNote(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
            } else {
                startForeground(NOTE_REC, recordingNote())
            }
        } catch (e: Exception) {
            State.error = "Android wouldn't let the dashcam record in the background: ${e.message}"
            State.changed()
            stopSelf()
            return
        }
        State.error = null
        State.recording = true
        State.startedAt = System.currentTimeMillis()
        State.changed()
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dashcam:recording").apply { acquire(12 * 60 * 60 * 1000L) }
        bumpG = settings.bump.g
        if (bumpG < Float.MAX_VALUE) {
            val sm = getSystemService(SensorManager::class.java)
            sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
        val r = Recorder(this, store, settings.quality, settings.segmentSeconds * 1000L, displayDegrees(), this)
        recorder = r
        r.start()
        // Clear out buffer files left from last time beyond the buffer size.
        io.execute { prune() }
    }

    fun setPreview(surface: Surface?) { recorder?.setPreview(surface) }

    fun save(reason: String) {
        val r = recorder ?: return
        val at = System.currentTimeMillis()
        val before = settings.beforeSeconds
        val after = settings.afterSeconds
        main.post { State.saving = true; State.changed(); updateNote() }
        io.execute { saver.start(at, before, after, reason, r.writing) }
    }

    private fun stopRecording() {
        val r = recorder
        if (r == null) { stopSelf(); return }
        getSystemService(SensorManager::class.java).unregisterListener(this)
        r.stop()
    }

    // Recorder.Listener: called on the recorder's thread.
    override fun onStarted(width: Int, height: Int) {
        main.post { State.width = width; State.height = height; State.changed() }
    }

    override fun onSegmentFinished(file: File) {
        io.execute {
            saver.segmentFinished(file)
            prune()
        }
    }

    override fun onStopped() {
        io.execute {
            saver.finishAll()
            prune()
            main.post { ended() }
        }
    }

    override fun onError(message: String) {
        main.post { State.error = message; State.changed() }
    }

    private fun ended() {
        recorder = null
        try { wake?.release() } catch (_: Exception) {}
        wake = null
        State.recording = false
        State.saving = false
        State.changed()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Runs on the io thread. Keeps the buffer at its size, and always leaves room on the phone. */
    private fun prune() {
        val writing = recorder?.writing
        val files = store.bufferFiles(writing)
        val protect = saver.protectedWindows()
        for (s in Policy.toPrune(files.map { it.second }, settings.bufferSegments, protect)) {
            files.firstOrNull { it.second == s }?.first?.delete()
        }
        var left = store.bufferFiles(writing)
        while (store.freeBytes() < Policy.RESERVE_BYTES && left.isNotEmpty()) {
            val oldest = left.first()
            if (protect.any { oldest.second.overlaps(it.first, it.second) }) break
            oldest.first.delete()
            left = left.drop(1)
        }
        if (store.freeBytes() < Policy.RESERVE_BYTES / 2) {
            main.post {
                State.error = "The phone is nearly full, so recording stopped. Delete some saved clips or other files."
                State.changed()
                stopRecording()
            }
        }
        val saving = saver.isSaving()
        main.post { if (State.saving != saving) { State.saving = saving; State.changed(); updateNote() } }
    }

    private fun onClipSaved(clip: Clip) {
        State.lastSaved = clip.reason
        State.changed()
        updateNote()
        val n = Notification.Builder(this, CH_SAVED)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle("Clip saved")
            .setContentText(clip.reason + ". It stays until you delete it.")
            .setContentIntent(openClips())
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTE_SAVED, n)
    }

    // Accelerometer: a hard bump saves a clip by itself, at most once every 20 seconds.
    override fun onSensorChanged(e: SensorEvent) {
        if (e.values.size < 3) return
        val g = Policy.gForce(e.values[0], e.values[1], e.values[2])
        val now = System.currentTimeMillis()
        if (g >= bumpG && now - lastBumpMs > 20_000) {
            lastBumpMs = now
            save("Bump detected (%.1f g)".format(g))
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onDestroy() {
        getSystemService(SensorManager::class.java).unregisterListener(this)
        recorder?.stop()
        try { wake?.release() } catch (_: Exception) {}
        if (instance === this) instance = null
        io.shutdown()
        super.onDestroy()
    }

    private fun recordingNote(): Notification {
        val text = when {
            State.saving -> "Saving a clip, still recording"
            else -> "Keeping the last ${settings.bufferMinutes} min. Older video is deleted."
        }
        return Notification.Builder(this, CH_REC)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle("Dashcam recording")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PI))
            .addAction(Notification.Action.Builder(null as Icon?, "Save clip", servicePi(ACTION_SAVE, 1)).build())
            .addAction(Notification.Action.Builder(null as Icon?, "Stop", servicePi(ACTION_STOP, 2)).build())
            .build()
    }

    private fun updateNote() {
        if (recorder == null) return
        getSystemService(NotificationManager::class.java).notify(NOTE_REC, recordingNote())
    }

    private fun servicePi(action: String, code: Int) =
        PendingIntent.getService(this, code, Intent(this, DashcamService::class.java).setAction(action), PI)

    private fun openClips() =
        PendingIntent.getActivity(this, 3, Intent(this, ClipsActivity::class.java), PI)

    private fun channels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_REC, getString(R.string.channel_rec), NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null); enableVibration(false); setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_SAVED, getString(R.string.channel_saved), NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null); enableVibration(false)
        })
    }

    private fun displayDegrees(): Int {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        return when (d?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    companion object {
        const val ACTION_START = "systems.victis.dashcam.START"
        const val ACTION_SAVE = "systems.victis.dashcam.SAVE"
        const val ACTION_STOP = "systems.victis.dashcam.STOP"
        private const val CH_REC = "recording"
        private const val CH_SAVED = "saved"
        private const val NOTE_REC = 1
        private const val NOTE_SAVED = 2
        private const val PI = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        @Volatile var instance: DashcamService? = null
            private set

        fun send(context: Context, action: String) {
            val i = Intent(context, DashcamService::class.java).setAction(action)
            if (action == ACTION_START) context.startForegroundService(i) else context.startService(i)
        }
    }
}
