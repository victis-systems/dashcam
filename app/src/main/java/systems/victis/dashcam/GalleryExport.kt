package systems.victis.dashcam

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Copies a saved clip into the phone's gallery (Movies/Rolling Dashcam), where other apps can see it. */
object GalleryExport {
    const val FOLDER = "Rolling Dashcam"

    /** Runs on a background thread. Returns the gallery addresses of the copies. */
    fun copy(context: Context, files: List<File>, baseName: String): List<Uri> {
        val out = mutableListOf<Uri>()
        files.forEachIndexed { i, f ->
            val name = if (files.size == 1) "$baseName.mp4" else "${baseName}_part${i + 1}.mp4"
            (if (Build.VERSION.SDK_INT >= 29) copyQ(context, f, name) else copyOld(context, f, name))?.let { out += it }
        }
        return out
    }

    private fun copyQ(context: Context, f: File, name: String): Uri? {
        val cr = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + FOLDER)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return null
        return try {
            cr.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) {
            cr.delete(uri, null, null)
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun copyOld(context: Context, f: File, name: String): Uri? {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), FOLDER)
        if (!dir.exists() && !dir.mkdirs()) return null
        val dest = File(dir, name)
        return try {
            f.copyTo(dest, overwrite = true)
            var result: Uri? = null
            val done = CountDownLatch(1)
            MediaScannerConnection.scanFile(context, arrayOf(dest.path), arrayOf("video/mp4")) { _, uri -> result = uri; done.countDown() }
            done.await(10, TimeUnit.SECONDS)
            result
        } catch (e: Exception) {
            null
        }
    }
}
