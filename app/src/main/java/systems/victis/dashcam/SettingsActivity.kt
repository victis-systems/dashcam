package systems.victis.dashcam

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import systems.victis.dashcam.Ui.body
import systems.victis.dashcam.Ui.button
import systems.victis.dashcam.Ui.column
import systems.victis.dashcam.Ui.heading

/** Each button shows its setting; pressing it moves to the next choice. */
class SettingsActivity : Activity() {
    private lateinit var s: Settings
    private lateinit var col: LinearLayout
    private val rows = mutableListOf<Pair<Button, () -> String>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        s = Settings(this)
        col = column()
        button(col, getString(R.string.back)) { finish() }
        heading(col, getString(R.string.settings))
        body(col, "Changes apply the next time you press Start recording.")

        row("Video quality") { "${s.quality}p, about ${Policy.megabytesPerMinute(s.quality)} MB a minute" }.also { b ->
            b.setOnClickListener { s.quality = next(Settings.QUALITIES, s.quality); refresh() }
        }
        row("Keep the last") { "${s.bufferMinutes} min (about ${s.bufferMinutes * Policy.megabytesPerMinute(s.quality)} MB of space)" }.also { b ->
            b.setOnClickListener { s.bufferMinutes = next(Settings.BUFFER_MINUTES, s.bufferMinutes); refresh() }
        }
        row("Save clip keeps, before the press") { Policy.beforeLabel(s.beforeSeconds) }.also { b ->
            b.setOnClickListener { s.beforeSeconds = next(Settings.BEFORE_SECONDS, s.beforeSeconds); refresh() }
        }
        row("And after the press") { if (s.afterSeconds == 0) "Nothing after" else Policy.duration(s.afterSeconds * 1000L) }.also { b ->
            b.setOnClickListener { s.afterSeconds = next(Settings.AFTER_SECONDS, s.afterSeconds); refresh() }
        }
        row("Save by itself on a bump") { s.bump.label }.also { b ->
            b.setOnClickListener { s.bump = next(Bump.entries, s.bump); refresh() }
        }
        body(col, "Video stays in the app's own storage on this phone and is never sent anywhere. The internet permission is optional and is only ever used to send a bug report you write. Nothing else in the app goes online, and your data stays on your phone. Saved clips stay until you delete them. Uninstalling the app deletes everything, so copy clips you need to the phone's gallery first.")
        body(col, "Report a bug sends your words, the app version and the Android version to the Victis bug intake (bugs.victis.systems), only when you tap Send.")
        button(col, "Report a bug") { systems.victis.reportbug.BugReport.open(this) }
        refresh()
    }

    private fun row(label: String, value: () -> String): Button {
        body(col, label)
        val b = button(col, "") {}
        rows += b to value
        return b
    }

    private fun refresh() = rows.forEach { (b, v) -> b.text = v() }

    private fun <T> next(list: List<T>, now: T): T = list[(list.indexOf(now) + 1) % list.size]
}
