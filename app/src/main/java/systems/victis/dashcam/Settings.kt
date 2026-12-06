package systems.victis.dashcam

import android.content.Context
import android.content.pm.ApplicationInfo

/** Everything the person can choose, kept on the phone in one small preferences file. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("dashcam", Context.MODE_PRIVATE)
    private val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    var quality: Int
        get() = prefs.getInt("quality", 1080)
        set(v) = prefs.edit().putInt("quality", v).apply()

    var bufferMinutes: Int
        get() = prefs.getInt("buffer_min", 10)
        set(v) = prefs.edit().putInt("buffer_min", v).apply()

    /** Seconds kept from before Save is pressed. -1 means everything in the buffer. */
    var beforeSeconds: Int
        get() = debugInt("debug_before_sec") ?: prefs.getInt("before_sec", 60)
        set(v) = prefs.edit().putInt("before_sec", v).apply()

    var afterSeconds: Int
        get() = debugInt("debug_after_sec") ?: prefs.getInt("after_sec", 30)
        set(v) = prefs.edit().putInt("after_sec", v).apply()

    var bump: Bump
        get() = Bump.from(prefs.getString("bump", Bump.NORMAL.name))
        set(v) = prefs.edit().putString("bump", v.name).apply()

    /** Each file in the buffer is this long. Short files mean little is lost if the phone dies mid-file. */
    val segmentSeconds: Int get() = debugInt("debug_seg_sec") ?: SEGMENT_SECONDS

    /** How many finished files the buffer keeps. */
    val bufferSegments: Int
        get() = debugInt("debug_buffer_segments") ?: Policy.segmentsFor(bufferMinutes, segmentSeconds)

    /** Test builds only: the emulator check uses short files so it runs in seconds, not minutes. */
    fun setDebug(key: String, value: Int?) {
        if (!debuggable) return
        prefs.edit().apply { if (value == null) remove(key) else putInt(key, value) }.apply()
    }

    private fun debugInt(key: String): Int? =
        if (debuggable && prefs.contains(key)) prefs.getInt(key, 0) else null

    companion object {
        const val SEGMENT_SECONDS = 30
        val QUALITIES = listOf(1080, 720)
        val BUFFER_MINUTES = listOf(3, 5, 10, 20, 30)
        val BEFORE_SECONDS = listOf(30, 60, 120, 300, -1)
        val AFTER_SECONDS = listOf(0, 15, 30, 60)
        val DEBUG_KEYS = listOf("debug_seg_sec", "debug_buffer_segments", "debug_before_sec", "debug_after_sec")
    }
}

/** How hard a bump has to be before a clip is saved by itself. Measured in g, beyond normal gravity. */
enum class Bump(val label: String, val g: Float) {
    OFF("Off", Float.MAX_VALUE),
    LOW("Only big crashes", 4.0f),
    NORMAL("Hard bumps", 2.5f),
    HIGH("Any sharp bump", 1.6f);

    companion object {
        fun from(name: String?) = entries.firstOrNull { it.name == name } ?: NORMAL
    }
}
