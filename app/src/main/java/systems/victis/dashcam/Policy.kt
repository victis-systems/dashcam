package systems.victis.dashcam

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/** A finished file of video: when it started and ended, in wall-clock milliseconds. */
data class Span(val startMs: Long, val endMs: Long) {
    fun overlaps(fromMs: Long, toMs: Long) = endMs > fromMs && startMs < toMs
}

/** The rules, kept apart from Android so the unit tests can check them. */
object Policy {
    /** Free space the dashcam always leaves on the phone. */
    const val RESERVE_BYTES = 400L * 1024 * 1024

    fun segmentsFor(bufferMinutes: Int, segmentSeconds: Int): Int =
        maxOf(1, ceil(bufferMinutes * 60.0 / segmentSeconds).toInt())

    /** Bits per second for a quality setting. Plenty for reading a number plate in daylight. */
    fun bitrate(quality: Int): Int = if (quality >= 1080) 12_000_000 else 6_000_000

    /** About how much phone storage one minute of video takes, in megabytes. */
    fun megabytesPerMinute(quality: Int): Int = bitrate(quality) / 8 * 60 / 1_000_000

    /**
     * The buffer files to delete, oldest first: everything beyond [keep] files, except files a save
     * still needs. [spans] must be sorted oldest first.
     */
    fun toPrune(spans: List<Span>, keep: Int, protect: List<Pair<Long, Long>>): List<Span> {
        val extra = spans.size - keep
        if (extra <= 0) return emptyList()
        return spans.take(extra).filter { s -> protect.none { (from, to) -> s.overlaps(from, to) } }
    }

    /** The window a save keeps: [before] seconds before the press (-1 = all of it) to [after] seconds after. */
    fun window(atMs: Long, beforeSeconds: Int, afterSeconds: Int): Pair<Long, Long> {
        val from = if (beforeSeconds < 0) 0L else atMs - beforeSeconds * 1000L
        return from to atMs + afterSeconds * 1000L
    }

    /** How hard a reading from the accelerometer is, in g beyond normal gravity. */
    fun gForce(x: Float, y: Float, z: Float): Float = abs(sqrt(x * x + y * y + z * z) / 9.80665f - 1f)

    /** Picks the video size: the asked-for height in 16:9 if the camera has it, then the nearest smaller size. */
    fun pickSize(sizes: List<Pair<Int, Int>>, wantHeight: Int, supported: (Int, Int) -> Boolean = { _, _ -> true }): Pair<Int, Int>? {
        val ok = sizes.filter { (w, h) -> w >= h && h <= wantHeight && w <= 1920 && supported(w, h) }
        val wide = ok.filter { (w, h) -> abs(w * 9 - h * 16) <= 16 }
        return (wide.maxByOrNull { it.first * it.second } ?: ok.maxByOrNull { it.first * it.second })
            ?: sizes.filter { supported(it.first, it.second) }.minByOrNull { it.first * it.second }
    }

    fun folderName(atMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(atMs))

    fun duration(ms: Long): String {
        val s = (ms + 500) / 1000
        return when {
            s < 60 -> "$s s"
            s % 60 == 0L -> "${s / 60} min"
            else -> "${s / 60} min ${s % 60} s"
        }
    }

    fun beforeLabel(sec: Int) = if (sec < 0) "Everything in the buffer" else duration(sec * 1000L)
}
