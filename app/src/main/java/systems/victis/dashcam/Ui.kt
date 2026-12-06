package systems.victis.dashcam

import android.app.Activity
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Small helpers so the plain screens are built the same way, without layout files. */
object Ui {
    fun Activity.dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    fun Activity.column(scroll: Boolean = true): LinearLayout {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        if (scroll) {
            val sv = ScrollView(this).apply { fitsSystemWindows = true; addView(col) }
            setContentView(sv)
        } else {
            col.fitsSystemWindows = true
            setContentView(col)
        }
        return col
    }

    fun Activity.heading(parent: LinearLayout, text: String): TextView =
        TextView(this, null, 0, R.style.Heading).apply {
            this.text = text; parent.addView(this, wrap())
        }

    fun Activity.body(parent: LinearLayout, text: String): TextView =
        TextView(this, null, 0, R.style.Body).apply {
            this.text = text; parent.addView(this, wrap())
        }

    fun Activity.button(parent: LinearLayout, text: String, style: Int = R.style.QuietButton, onClick: (View) -> Unit): Button =
        Button(this, null, 0, style).apply {
            this.text = text
            isAllCaps = false
            setOnClickListener(onClick)
            parent.addView(this, wrap().apply { topMargin = dp(12) })
        }

    fun wrap() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
}
