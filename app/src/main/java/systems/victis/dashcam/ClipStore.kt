package systems.victis.dashcam

import java.io.File

/**
 * Where the video lives: in the app's own private storage, so no other app can read it.
 *   buffer/<startMs>.mp4          the rolling buffer; oldest files are deleted as new ones arrive
 *   saved/<date_time>/clip.mp4    a saved clip; never deleted by the app, only by the person
 *   saved/<date_time>/info.txt    why it was saved and when
 * A buffer file's end time is its last-modified time.
 */
class ClipStore(root: File) {
    val buffer = File(root, "buffer").apply { mkdirs() }
    val saved = File(root, "saved").apply { mkdirs() }

    fun newSegment(startMs: Long): File = File(buffer, "$startMs.mp4")

    fun spanOf(f: File): Span? {
        val start = f.nameWithoutExtension.toLongOrNull() ?: return null
        return Span(start, maxOf(start, f.lastModified()))
    }

    /** Finished buffer files, oldest first. [writing] is the file being recorded right now. */
    fun bufferFiles(writing: File? = null): List<Pair<File, Span>> =
        (buffer.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".mp4") && it != writing }
            .mapNotNull { f -> spanOf(f)?.let { f to it } }
            .sortedBy { it.second.startMs }

    fun clips(): List<Clip> =
        (saved.listFiles() ?: emptyArray()).filter { it.isDirectory }
            .map { Clip(it) }
            .sortedByDescending { it.atMs }

    fun freeBytes(): Long = buffer.usableSpace

    fun bufferBytes(): Long = (buffer.listFiles() ?: emptyArray()).sumOf { it.length() }
}

/** One saved clip: a folder holding clip.mp4 (or its parts, while it's still being saved). */
class Clip(val dir: File) {
    private val info: Map<String, String> by lazy {
        val f = File(dir, "info.txt")
        if (!f.exists()) emptyMap() else f.readLines().mapNotNull { line ->
            val i = line.indexOf('='); if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
        }.toMap()
    }
    val atMs: Long get() = info["at"]?.toLongOrNull() ?: dir.lastModified()
    val reason: String get() = info["reason"] ?: "Saved"
    val video: File get() = File(dir, "clip.mp4")

    /** The files to play, in order: the joined clip, or its parts if joining didn't happen. */
    fun files(): List<File> =
        if (video.exists()) listOf(video)
        else (dir.listFiles() ?: emptyArray()).filter { it.name.endsWith(".mp4") }
            .sortedBy { it.nameWithoutExtension.toLongOrNull() ?: 0L }

    fun bytes(): Long = (dir.listFiles() ?: emptyArray()).sumOf { it.length() }

    fun delete(): Boolean = dir.deleteRecursively()

    companion object {
        fun write(dir: File, atMs: Long, reason: String) {
            dir.mkdirs()
            File(dir, "info.txt").writeText("at=$atMs\nreason=$reason\n")
        }
    }
}
