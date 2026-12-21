package app.sila.tts.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Framework-only share provider (no AndroidX FileProvider): serves files from
 * files/history, files/voices-custom and cache. Uri path is the file name only.
 */
class ShareProvider : ContentProvider() {

    private fun roots(): List<File> {
        val ctx = context ?: throw IllegalStateException("no context")
        return listOf(
            File(ctx.filesDir, "history"),
            File(ctx.filesDir, "voices-custom"),
            File(ctx.filesDir, "logs"),
            ctx.cacheDir,
        )
    }

    private fun resolve(uri: Uri): File {
        val name = uri.lastPathSegment ?: throw FileNotFoundException("bad uri")
        val plain = File(name).name
        for (root in roots()) {
            val f = File(root, plain)
            if (f.isFile) return f
        }
        throw FileNotFoundException(plain)
    }

    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String {
        val n = resolve(uri).name.lowercase()
        return when {
            n.endsWith(".wav") -> "audio/wav"
            n.endsWith(".mp3") -> "audio/mpeg"
            n.endsWith(".m4a") -> "audio/mp4"
            n.endsWith(".csv") -> "text/csv"
            n.endsWith(".log") -> "text/plain"
            else -> "application/octet-stream"
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r" && mode != "rw") throw FileNotFoundException("mode $mode")
        val f = resolve(uri)
        val pfdMode = if (mode.contains("w")) ParcelFileDescriptor.MODE_READ_WRITE else ParcelFileDescriptor.MODE_READ_ONLY
        return ParcelFileDescriptor.open(f, pfdMode)
    }
}
