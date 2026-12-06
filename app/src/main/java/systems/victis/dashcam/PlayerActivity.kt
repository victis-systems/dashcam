package systems.victis.dashcam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.VideoView
import systems.victis.dashcam.Ui.body
import systems.victis.dashcam.Ui.button
import systems.victis.dashcam.Ui.dp
import java.io.File
import java.util.concurrent.Executors

/** Plays one saved clip, with buttons to copy it to the gallery, share it, or delete it. */
class PlayerActivity : Activity() {
    private lateinit var clip: Clip
    private lateinit var video: VideoView
    private lateinit var label: TextView
    private lateinit var note: TextView
    private var files = listOf<File>()
    private var part = 0
    private var shared: List<Uri> = emptyList()
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dir = File(intent.getStringExtra(EXTRA_DIR) ?: run { finish(); return })
        clip = Clip(dir)
        files = clip.files()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        setContentView(col)
        button(col, getString(R.string.back)) { finish() }
        label = body(col, "")
        video = VideoView(this)
        col.addView(video, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        video.setOnCompletionListener { if (part + 1 < files.size) play(part + 1) }
        // The video plays muted anyway: the dashcam records no sound.
        video.setOnPreparedListener { it.setVolume(0f, 0f); video.start() }
        video.setOnClickListener { if (video.isPlaying) video.pause() else video.start() }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(row, Ui.wrap())
        val col2 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row.addView(col2, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        button(col2, getString(R.string.copy_gallery), R.style.BigButton) { copyToGallery(false) }
        val col3 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0) }
        row.addView(col3, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        button(col3, getString(R.string.share)) { copyToGallery(true) }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(row2, Ui.wrap())
        val c4 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row2.addView(c4, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val nextBtn: Button = button(c4, "Next part") { if (files.isNotEmpty()) play((part + 1) % files.size) }
        if (files.size < 2) nextBtn.isEnabled = false
        val c5 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0) }
        row2.addView(c5, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        button(c5, getString(R.string.delete)) { confirmDelete() }
        note = body(col, "")
        if (files.isEmpty()) label.text = "This clip has no video." else play(0)
    }

    private fun play(i: Int) {
        part = i
        label.text = clip.reason + if (files.size > 1) " · part ${i + 1} of ${files.size}" else ""
        video.setVideoPath(files[i].path)
    }

    private fun copyToGallery(thenShare: Boolean) {
        if (files.isEmpty()) return
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), if (thenShare) 2 else 1)
            return
        }
        if (thenShare && shared.isNotEmpty()) { share(); return }
        note.text = "Copying…"
        io.execute {
            val uris = GalleryExport.copy(this, files, "DashCamLife_" + clip.dir.name)
            runOnUiThread {
                if (uris.isEmpty()) { note.text = "Couldn't copy it. Is the phone full?"; return@runOnUiThread }
                shared = uris
                note.text = "Copied to the gallery, in Movies/${GalleryExport.FOLDER}."
                if (thenShare) share()
            }
        }
    }

    private fun share() {
        val i = if (shared.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, shared[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(shared))
        i.type = "video/mp4"
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, getString(R.string.share)))
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) copyToGallery(code == 2)
        else note.text = "The phone said no, so the clip wasn't copied."
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setMessage(R.string.delete_q)
            .setPositiveButton(R.string.delete) { _, _ ->
                video.stopPlayback()
                clip.delete()
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    companion object { const val EXTRA_DIR = "dir" }
}
