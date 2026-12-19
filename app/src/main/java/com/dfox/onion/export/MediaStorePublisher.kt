package com.dfox.onion.export

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.dfox.onion.audio.mixMime
import java.io.File

/**
 * Publishes a finished export into shared storage with MediaStore: mixes into Music/Onion (so they show up in music players),
 * stems zips into Download/Onion. No picker and no storage permission: an app may always add its own files this way on Android 10+.
 * The item is hidden (IS_PENDING) until every byte is written, so a player never sees half a file, and a failed copy leaves nothing behind.
 * Android 8 and 9 would need the legacy storage permission, so there [available] is false and the app keeps using the document picker.
 */
object MediaStorePublisher {
    val available: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** Returns the content:// URI of the new item, or null if it could not be written. */
    fun publish(ctx: Context, file: File, projectName: String, format: String, stems: Boolean): Uri? {
        if (!available || !file.isFile) return null
        val resolver = ctx.contentResolver
        val displayName = PublishNames.displayName(projectName, format, stems)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, if (stems) "application/zip" else mixMime(format))
            put(MediaStore.MediaColumns.RELATIVE_PATH, PublishNames.relativePath(stems))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (!stems) {
                put(MediaStore.Audio.Media.TITLE, PublishNames.cleanTitle(projectName))
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
            }
        }
        val collection = if (stems) MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        val ok = runCatching {
            val out = resolver.openOutputStream(uri, "w") ?: error("No output stream")
            out.use { o -> file.inputStream().use { it.copyTo(o) } }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null) > 0
        }.getOrDefault(false)
        if (!ok) { runCatching { resolver.delete(uri, null, null) }; return null }
        return uri
    }
}
