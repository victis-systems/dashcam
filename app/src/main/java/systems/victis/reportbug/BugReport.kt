// Victis "Report a bug" screen for native Android apps. Apache-2.0. Android framework classes only, no libraries.
//
// Derek, 2026-12-07: "put bug report service live and put it in all the new apps and all the apps being created".
// The report goes to the Victis bug intake (https://bugs.victis.systems/report), which removes email addresses, IPs,
// links and long numbers, keeps no sender, and files it for the weekly bug bot. Only what the screen shows is sent:
// the app, its version, the Android version and the person's words, and only when they tap Send.
// Offline first: a report made with no connection waits in this app's own storage and Android's job scheduler sends it
// as soon as there is a connection, even if the app is closed; it is also tried each time the app opens.
//
// Setup (keep this file identical in every app; master copy Z:\Workshop\VictisApps\_kits\report-bug\android\):
//   1. Put this file at app/src/main/java/systems/victis/reportbug/BugReport.kt.
//   2. AndroidManifest.xml:
//        <uses-permission android:name="android.permission.INTERNET" />
//        <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />  (Android needs it for a job that waits for a connection)
//        <activity android:name="systems.victis.reportbug.ReportBugActivity" android:exported="false" android:label="Report a bug" />
//        <service android:name="systems.victis.reportbug.ReportBugJobService"
//            android:permission="android.permission.BIND_JOB_SERVICE" android:exported="false" />
//   3. In the main activity's onCreate: BugReport.configure(this, "plant-care", "Plant Care Life")
//      (the repo name and the app's name), and on the settings/More screen a "Report a bug" row that calls
//      BugReport.open(this).
package systems.victis.reportbug

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object BugReport {
    const val ENDPOINT = "https://bugs.victis.systems/report"
    private const val PREFS = "victis_bug_reports"
    private const val JOB_ID = 731_0420
    private const val MAX_PENDING = 10
    const val MAX_TEXT = 4000
    const val MIN_TEXT = 10

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Call from the main activity's onCreate. Also sends anything still waiting. */
    fun configure(c: Context, repo: String, name: String) {
        prefs(c).edit().putString("app", repo).putString("name", name).apply()
        if (pending(c).length() > 0) { schedule(c); thread(name = "bug-report-flush") { flush(c) } }
    }

    fun open(a: Activity) = a.startActivity(Intent(a, ReportBugActivity::class.java))

    fun appName(c: Context) = prefs(c).getString("name", null) ?: c.applicationInfo.loadLabel(c.packageManager).toString()

    fun version(c: Context): String = try {
        @Suppress("DEPRECATION")
        (c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "unknown").take(24)
    } catch (e: Exception) { "unknown" }

    fun report(c: Context, text: String): JSONObject = JSONObject()
        .put("app", prefs(c).getString("app", null) ?: c.packageName)
        .put("version", version(c))
        .put("android", Build.VERSION.RELEASE.take(24))
        .put("description", text.take(MAX_TEXT))

    @Synchronized fun pending(c: Context): JSONArray = try { JSONArray(prefs(c).getString("pending", "[]")) } catch (e: Exception) { JSONArray() }

    @Synchronized private fun save(c: Context, a: JSONArray) {
        val from = maxOf(0, a.length() - MAX_PENDING)
        val out = JSONArray(); for (i in from until a.length()) out.put(a.get(i))
        prefs(c).edit().putString("pending", out.toString()).commit()
    }

    /** Keeps the report on the device first, then asks Android to send it once there is a connection. */
    fun add(c: Context, text: String) {
        synchronized(this) { val a = pending(c); a.put(report(c, text)); save(c, a) }
        schedule(c)
    }

    fun schedule(c: Context) {
        // Never lets a report break the app: if the job can't be set up, the report still goes the next time the app opens.
        try {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return // minSdk 21 safe
            js.schedule(JobInfo.Builder(JOB_ID, ComponentName(c, ReportBugJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
        } catch (e: Exception) { }
    }

    private enum class Result { SENT, DROP, LATER }

    private fun post(r: JSONObject): Result = try {
        val conn = URL(ENDPOINT).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000; conn.readTimeout = 15000
        conn.doOutput = true
        conn.useCaches = false
        conn.setRequestProperty("Content-Type", "application/json")
        conn.outputStream.use { it.write(r.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        conn.disconnect()
        when {
            code in 200..299 -> Result.SENT
            code in 400..499 && code != 408 && code != 429 -> Result.DROP // the intake will never take it
            else -> Result.LATER
        }
    } catch (e: Exception) { Result.LATER }

    /** Sends what is waiting, oldest first. Runs off the main thread. Returns how many are still waiting. */
    fun flush(c: Context): Int {
        while (true) {
            val first = synchronized(this) { pending(c).let { if (it.length() == 0) null else it.getJSONObject(0) } } ?: return 0
            when (post(first)) {
                Result.LATER -> return pending(c).length()
                else -> synchronized(this) {
                    val a = pending(c); val out = JSONArray()
                    for (i in 0 until a.length()) if (i > 0 || a.getJSONObject(0).toString() != first.toString()) out.put(a.get(i))
                    save(c, out)
                }
            }
        }
    }
}

/** Android runs this when there is a connection and a report is waiting. */
class ReportBugJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "bug-report-job") { val left = BugReport.flush(this); jobFinished(params, left > 0) }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}

/** The screen: what happened, exactly what gets sent, Send. */
class ReportBugActivity : Activity() {
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Report a bug"
        val name = BugReport.appName(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(28)) }
        fun text(s: String, size: Float = 16f, bold: Boolean = false) = TextView(this).apply {
            this.text = s; textSize = size; if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(8))
        }
        col.addView(text("Report a bug", 22f, true))
        col.addView(text("Tell us what went wrong. It goes to the people who fix $name.", 15f))
        col.addView(text("What happened, and what did you expect?", 16f, true))
        val input = EditText(this).apply {
            hint = "For example: I tapped Save and my entry disappeared."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 5; gravity = Gravity.TOP or Gravity.START
            filters = arrayOf(android.text.InputFilter.LengthFilter(BugReport.MAX_TEXT))
            contentDescription = "What happened, and what did you expect?"
        }
        col.addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val what = text("", 14f).apply { setPadding(dp(12), dp(10), dp(12), dp(10)); setBackgroundColor(0x1F808080) }
        col.addView(what, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12); bottomMargin = dp(12) })
        col.addView(text("That is everything that is sent: no name, email, location or anything that identifies you or this phone. Please leave out personal details. It is sent only when you tap Send. With no connection it waits on this phone and sends by itself when you are back online.", 14f))
        val status = text("", 15f).apply { accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE }
        col.addView(status)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        val cancel = Button(this).apply { text = "Cancel"; minHeight = dp(48); setOnClickListener { finish() } }
        val send = Button(this).apply { text = "Send"; minHeight = dp(48); isEnabled = false }
        row.addView(cancel); row.addView(send)
        col.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        fun paint() {
            val t = input.text.toString().trim()
            val r = BugReport.report(this, t.ifEmpty { "(your words go here)" })
            what.text = "What gets sent\nApp: $name · Version: ${r.getString("version")} · Android ${r.getString("android")}\n\n${r.getString("description")}"
            send.isEnabled = t.replace(Regex("\\s"), "").length >= BugReport.MIN_TEXT
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = paint()
        })
        send.setOnClickListener {
            val t = input.text.toString().trim()
            BugReport.add(this, t)
            send.isEnabled = false; input.isEnabled = false; cancel.text = "Close"
            status.text = "Sending…"
            thread(name = "bug-report-send") {
                val left = BugReport.flush(applicationContext)
                runOnUiThread {
                    status.text = if (left > 0) "You're offline, so it's saved on this phone. It sends by itself when you're back online." else "Thanks, it is sent."
                    send.visibility = android.view.View.GONE
                }
            }
        }
        paint()
        setContentView(ScrollView(this).apply { addView(col); fitsSystemWindows = true })
    }
}
