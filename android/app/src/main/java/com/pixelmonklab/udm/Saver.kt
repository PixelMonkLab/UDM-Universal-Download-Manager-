package com.pixelmonklab.udm

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Puts finished files where people look for them: videos in Gallery (Movies/UDM), music in Music/UDM, the rest in Download/UDM. */
object Saver {
    data class Saved(val uri: Uri, val name: String, val mime: String)

    fun mimeOf(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"

    fun publish(ctx: Context, src: File, album: String? = null): Saved {
        val name = src.name
        val sub = album?.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_")?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
            ?.let { "UDM/$it" } ?: "UDM"
        val mime = mimeOf(name)
        val (dir, collection) = when {
            mime.startsWith("video/") -> Environment.DIRECTORY_MOVIES to
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else null
            mime.startsWith("audio/") -> Environment.DIRECTORY_MUSIC to
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else null
            mime.startsWith("image/") -> Environment.DIRECTORY_PICTURES to
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else null
            else -> Environment.DIRECTORY_DOWNLOADS to
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else null
        }
        if (Build.VERSION.SDK_INT >= 29 && collection != null) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/$sub")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val r = ctx.contentResolver
            val uri = r.insert(collection, values) ?: error("Could not create the file in $dir/$sub")
            try {
                r.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out, 1 shl 16) } }
                values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                r.update(uri, values, null, null)
            } catch (e: Exception) {
                r.delete(uri, null, null); throw e
            }
            src.delete()
            val finalName = r.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: name
            return Saved(uri, finalName, mime)
        }
        // Android 8-9: plain folders + media scan
        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStoragePublicDirectory(dir), sub).apply { mkdirs() }
        var dest = File(folder, name)
        var n = 1
        while (dest.exists()) dest = File(folder, "${name.substringBeforeLast('.')} ($n).${name.substringAfterLast('.')}").also { n++ }
        src.copyTo(dest); src.delete()
        val latch = CountDownLatch(1)
        var scanned: Uri? = null
        MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), arrayOf(mime)) { _, u -> scanned = u; latch.countDown() }
        latch.await(10, TimeUnit.SECONDS)
        return Saved(scanned ?: Uri.fromFile(dest), dest.name, mime)
    }
}
