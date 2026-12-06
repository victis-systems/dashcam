package systems.victis.dashcam

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.LinearLayout
import systems.victis.dashcam.Ui.body
import systems.victis.dashcam.Ui.button
import systems.victis.dashcam.Ui.column
import systems.victis.dashcam.Ui.heading
import java.util.concurrent.Executors

class ClipsActivity : Activity() {
    private lateinit var col: LinearLayout
    private lateinit var list: LinearLayout
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = column()
        button(col, getString(R.string.back)) { finish() }
        heading(col, getString(R.string.saved_clips))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list, Ui.wrap())
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        val store = ClipStore(filesDir)
        io.execute {
            val rows = store.clips().map { c ->
                val ms = c.files().sumOf { Joiner.durationMs(it) }
                Triple(c, ms, c.bytes())
            }
            runOnUiThread { show(rows) }
        }
    }

    private fun show(rows: List<Triple<Clip, Long, Long>>) {
        list.removeAllViews()
        if (rows.isEmpty()) { body(list, getString(R.string.no_clips)); return }
        val total = rows.sumOf { it.third }
        body(list, "${rows.size} saved, using ${total / (1024 * 1024)} MB.")
        for ((clip, ms, _) in rows) {
            val whenText = DateUtils.formatDateTime(this, clip.atMs,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL)
            val len = if (ms > 0) Policy.duration(ms) else "still saving"
            button(list, "$whenText\n${clip.reason} · $len") {
                startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_DIR, clip.dir.path))
            }
        }
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }
}
