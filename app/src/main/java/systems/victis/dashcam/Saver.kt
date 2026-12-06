package systems.victis.dashcam

import java.io.File

/**
 * Turns a press of Save (or a bump) into a saved clip. A save keeps a window of time around the press:
 * buffer files from before it are taken at once, and files still to come are taken as they finish.
 * When the window is complete the files are joined into one clip.mp4.
 * Runs on one background thread only (the service's io thread).
 */
class Saver(private val store: ClipStore, private val onDone: (Clip) -> Unit) {
    private class Pending(val dir: File, val fromMs: Long, val toMs: Long)
    private val pending = mutableListOf<Pending>()

    /** Windows still being filled; the buffer must not delete files inside them. */
    fun protectedWindows(): List<Pair<Long, Long>> = pending.map { it.fromMs to it.toMs }

    fun isSaving(): Boolean = pending.isNotEmpty()

    fun start(atMs: Long, beforeSeconds: Int, afterSeconds: Int, reason: String, writing: File?): File {
        val (from, to) = Policy.window(atMs, beforeSeconds, afterSeconds)
        var dir = File(store.saved, Policy.folderName(atMs))
        var n = 2
        while (dir.exists()) dir = File(store.saved, Policy.folderName(atMs) + "_" + n++)
        Clip.write(dir, atMs, reason)
        val p = Pending(dir, from, to)
        pending += p
        // Files already finished: from the buffer, or from an earlier save that took them first.
        for ((f, span) in store.bufferFiles(writing)) if (span.overlaps(from, to)) take(f, p)
        for (c in store.clips()) {
            if (c.dir == dir) continue
            for (f in c.files()) {
                if (f == c.video) continue
                val span = store.spanOf(f) ?: continue
                if (span.overlaps(from, to) && !File(dir, f.name).exists()) copy(f, File(dir, f.name))
            }
        }
        return dir
    }

    /** A buffer file has just finished recording. */
    fun segmentFinished(f: File) {
        val span = store.spanOf(f) ?: return
        val takers = pending.filter { span.overlaps(it.fromMs, it.toMs) }
        if (takers.isNotEmpty()) {
            val first = takers[0]
            for (p in takers.drop(1)) copy(f, File(p.dir, f.name))
            take(f, first)
        }
        for (p in pending.filter { span.endMs >= it.toMs }) finish(p)
    }

    /** Recording stopped: every save ends with what it has. */
    fun finishAll() {
        for (p in pending.toList()) finish(p)
    }

    private fun finish(p: Pending) {
        pending.remove(p)
        val clip = Clip(p.dir)
        val parts = clip.files()
        if (parts.isEmpty()) { p.dir.deleteRecursively(); return }
        if (Joiner.join(parts, clip.video)) parts.forEach { it.delete() }
        onDone(clip)
    }

    private fun take(f: File, p: Pending) {
        val dest = File(p.dir, f.name)
        val time = f.lastModified()
        if (!f.renameTo(dest)) copy(f, dest).also { f.delete() }
        dest.setLastModified(time)
    }

    private fun copy(from: File, to: File) {
        val time = from.lastModified()
        from.copyTo(to, overwrite = true)
        to.setLastModified(time)
    }
}
