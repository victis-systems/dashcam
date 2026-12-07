package systems.victis.dashcam

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var preview: TextureView
    private lateinit var hint: TextView
    private lateinit var badge: TextView
    private lateinit var status: TextView
    private lateinit var detail: TextView
    private lateinit var save: Button
    private lateinit var startStop: Button
    private lateinit var clips: Button
    private var surface: Surface? = null
    private var shownSize = 0 to 0
    private val ui = Handler(Looper.getMainLooper())
    private val onState: () -> Unit = { ui.post { render() } }
    private val tick = object : Runnable {
        override fun run() { render(); ui.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        systems.victis.reportbug.BugReport.configure(this, "dashcam", "Dash Cam Life")
        settings = Settings(this)
        preview = findViewById(R.id.preview)
        hint = findViewById(R.id.preview_hint)
        badge = findViewById(R.id.rec_badge)
        status = findViewById(R.id.status)
        detail = findViewById(R.id.detail)
        save = findViewById(R.id.save)
        startStop = findViewById(R.id.start_stop)
        clips = findViewById(R.id.clips)

        save.setOnClickListener {
            DashcamService.instance?.save("Saved by you")
            save.text = "Saving…"
        }
        startStop.setOnClickListener { if (DashcamService.State.recording) stop() else start() }
        clips.setOnClickListener { startActivity(Intent(this, ClipsActivity::class.java)) }
        findViewById<Button>(R.id.settings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { attachPreview() }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) { transform() }
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { detachPreview(); return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        debugExtras(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        debugExtras(intent)
    }

    override fun onStart() {
        super.onStart()
        DashcamService.State.listeners += onState
        ui.post(tick)
        attachPreview()
    }

    override fun onStop() {
        DashcamService.State.listeners -= onState
        ui.removeCallbacks(tick)
        detachPreview()
        super.onStop()
    }

    private fun start() {
        val need = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (need.isNotEmpty()) { requestPermissions(need.toTypedArray(), REQ_START); return }
        DashcamService.State.error = null
        DashcamService.send(this, DashcamService.ACTION_START)
        // The service is created a moment later; show the preview once it is.
        ui.postDelayed({ attachPreview(); render() }, 400)
        render()
    }

    private fun stop() {
        detachPreview()
        DashcamService.send(this, DashcamService.ACTION_STOP)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (code != REQ_START) return
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) start()
        else { DashcamService.State.error = getString(R.string.need_camera); render() }
    }

    private fun attachPreview() {
        val st = DashcamService.State
        val svc = DashcamService.instance ?: return
        if (!st.recording || st.width == 0) return
        val tex = preview.surfaceTexture
        if (tex == null) { preview.visibility = View.VISIBLE; return }
        if (surface != null && shownSize == (st.width to st.height)) return
        tex.setDefaultBufferSize(st.width, st.height)
        surface?.release()
        val s = Surface(tex)
        surface = s
        shownSize = st.width to st.height
        fitPreview()
        svc.setPreview(s)
    }

    private fun detachPreview() {
        DashcamService.instance?.setPreview(null)
        surface?.release()
        surface = null
        shownSize = 0 to 0
    }

    /** Keeps the picture's shape: letterboxed inside the black box. */
    private fun fitPreview() {
        val box = findViewById<FrameLayout>(R.id.preview_box)
        val (w, h) = shownSize
        if (w == 0 || box.width == 0) return
        val scale = minOf(box.width.toFloat() / w, box.height.toFloat() / h)
        val lp = preview.layoutParams as FrameLayout.LayoutParams
        lp.width = (w * scale).toInt(); lp.height = (h * scale).toInt()
        lp.gravity = android.view.Gravity.CENTER
        preview.layoutParams = lp
        preview.post { transform() }
    }

    /** The camera's picture arrives turned for a phone held upright; turn it back for landscape. */
    @Suppress("DEPRECATION")
    private fun transform() {
        val vw = preview.width.toFloat(); val vh = preview.height.toFloat()
        val (w, h) = shownSize
        if (vw == 0f || w == 0) return
        val rotation = windowManager.defaultDisplay.rotation
        val m = Matrix()
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            val view = RectF(0f, 0f, vw, vh)
            val buf = RectF(0f, 0f, h.toFloat(), w.toFloat())
            buf.offset(view.centerX() - buf.centerX(), view.centerY() - buf.centerY())
            m.setRectToRect(view, buf, Matrix.ScaleToFit.FILL)
            val s = maxOf(vh / h, vw / w)
            m.postScale(s, s, view.centerX(), view.centerY())
            m.postRotate(90f * (rotation - 2), view.centerX(), view.centerY())
        } else if (rotation == Surface.ROTATION_180) {
            m.postRotate(180f, vw / 2, vh / 2)
        }
        preview.setTransform(m)
    }

    private fun render() {
        val st = DashcamService.State
        val rec = st.recording
        status.text = getString(if (rec) R.string.recording else R.string.not_recording)
        status.setTextColor(if (rec) getColor(R.color.rec) else 0xFFFFFFFF.toInt())
        badge.visibility = if (rec) View.VISIBLE else View.GONE
        startStop.text = getString(if (rec) R.string.stop else R.string.start)
        save.isEnabled = rec
        save.text = if (st.saving) "Saving…" else getString(R.string.save)
        val lines = mutableListOf<String>()
        st.error?.let { lines += it }
        if (rec) {
            val keep = settings.bufferMinutes
            val have = minOf((System.currentTimeMillis() - st.startedAt) / 1000, keep * 60L)
            lines += "Keeps the last $keep min. ${Policy.duration(have * 1000)} so far."
            if (st.width > 0) lines += "${st.height}p video, no sound."
            lines += getString(R.string.screen_off_ok)
            st.lastSaved?.let { lines += "Last saved: $it." }
        } else {
            lines += "Save keeps ${Policy.beforeLabel(settings.beforeSeconds).lowercase()} before you press it" +
                (if (settings.afterSeconds > 0) " and ${Policy.duration(settings.afterSeconds * 1000L)} after." else ".")
            lines += "Bump saving: ${settings.bump.label.lowercase()}."
        }
        detail.text = lines.joinToString("\n")
        hint.visibility = if (rec && surface != null) View.GONE else View.VISIBLE
        hint.text = if (rec) "Recording. The picture shows here." else getString(R.string.press_start)
        preview.visibility = if (rec) View.VISIBLE else View.GONE
        val n = ClipStore(filesDir).saved.list()?.size ?: 0
        clips.text = if (n == 0) getString(R.string.saved_clips) else "${getString(R.string.saved_clips)} ($n)"
        if (rec && surface == null) attachPreview()
    }

    /** Test builds only: lets the emulator check use short files and start recording without taps. */
    private fun debugExtras(i: Intent?) {
        if (i == null || (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        for (k in Settings.DEBUG_KEYS) if (i.hasExtra(k)) settings.setDebug(k, i.getIntExtra(k, 0).takeIf { it > 0 })
        if (i.getBooleanExtra("debug_clear", false)) Settings.DEBUG_KEYS.forEach { settings.setDebug(it, null) }
        if (i.getBooleanExtra("debug_start", false) && !DashcamService.State.recording) start()
    }

    companion object { private const val REQ_START = 1 }
}
