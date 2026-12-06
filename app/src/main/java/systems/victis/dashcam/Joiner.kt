package systems.victis.dashcam

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** Joins buffer files into one video, without re-encoding: the samples are copied as they are. */
object Joiner {
    fun join(parts: List<File>, out: File): Boolean {
        if (parts.isEmpty()) return false
        val tmp = File(out.parentFile, out.name + ".part")
        tmp.delete()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            muxer = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(rotation(parts[0]))
            var track = -1
            var offsetUs = 0L
            val buf = ByteBuffer.allocate(8 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            for (p in parts) {
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(p.path)
                    val i = (0 until ex.trackCount).firstOrNull {
                        ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                    } ?: continue
                    if (track < 0) {
                        track = muxer.addTrack(ex.getTrackFormat(i))
                        muxer.start()
                        started = true
                    }
                    ex.selectTrack(i)
                    var first = -1L
                    var last = 0L
                    while (true) {
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) break
                        val t = ex.sampleTime
                        if (first < 0) first = t
                        if (t > last) last = t
                        val key = (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        info.set(0, size, offsetUs + (t - first), if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer.writeSampleData(track, buf, info)
                        ex.advance()
                    }
                    if (first >= 0) offsetUs += (last - first) + FRAME_US
                } finally {
                    ex.release()
                }
            }
            if (!started) return false
            muxer.stop()
            muxer.release()
            muxer = null
            return tmp.renameTo(out)
        } catch (e: Exception) {
            return false
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            if (!out.exists()) tmp.delete()
        }
    }

    fun rotation(f: File): Int = try {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(f.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        } finally { r.release() }
    } catch (_: Exception) { 0 }

    fun durationMs(f: File): Long = try {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(f.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally { r.release() }
    } catch (_: Exception) { 0L }

    private const val FRAME_US = 33_333L
}
