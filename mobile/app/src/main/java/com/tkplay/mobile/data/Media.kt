package com.tkplay.mobile.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The phone's shared music/video archive (MediaStore). */
object Media {
    /** Moves a finished download to Music/TKPlay or Movies/TKPlay, where other apps see it too. */
    fun publish(context: Context, file: File, kind: Kind, title: String, artist: String, folder: String = ""): Uri {
        val audio = kind == Kind.AUDIO
        val mime = when (file.extension.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "opus", "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/x-wav"
            "webm" -> if (audio) "audio/webm" else "video/webm"
            "mkv" -> "video/x-matroska"
            else -> if (audio) "audio/mpeg" else "video/mp4"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (audio) "Music/TKPlay" else "Movies/TKPlay") + subfolder(folder))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.MediaColumns.TITLE, title)
            if (artist.isNotEmpty()) put(MediaStore.MediaColumns.ARTIST, artist)
            if (audio) put(MediaStore.Audio.Media.IS_MUSIC, 1)
        }
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val target = if (audio) MediaStore.Audio.Media.getContentUri(volume) else MediaStore.Video.Media.getContentUri(volume)
        val resolver = context.contentResolver
        val uri = resolver.insert(target, values) ?: error(tx("Couldn't add the file to the phone's library.", "Dosya telefon arşivine eklenemedi."))
        try {
            resolver.openOutputStream(uri).use { out ->
                file.inputStream().use { it.copyTo(out ?: error(tx("Couldn't write the file.", "Dosya yazılamadı."))) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    internal fun clean(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim()
    private fun subfolder(name: String) = clean(name).take(60).let { if (it.isEmpty()) "" else "/$it" }

    /** Saves a picture to Pictures/TKPlay, where the gallery shows it. The same picture isn't saved twice. */
    fun saveImage(context: Context, bytes: ByteArray, title: String, type: String, folder: String = "") {
        val resolver = context.contentResolver
        val target = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val name = clean(title).take(120).ifEmpty { "TKPlay" } + ".$type"
        val path = "Pictures/TKPlay" + subfolder(folder)
        resolver.query(
            target, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.SIZE} = ?",
            arrayOf(name, "$path/", bytes.size.toString()), null,
        )?.use { if (it.moveToFirst()) return }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, if (type == "jpg") "image/jpeg" else "image/$type")
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(target, values) ?: error(tx("Couldn't create the file.", "Dosya oluşturulamadı."))
        try {
            resolver.openOutputStream(uri).use { (it ?: error(tx("Couldn't write the file.", "Dosya yazılamadı."))).write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** Writes text files such as lyrics, subtitles and backups to Downloads/TKPlay. */
    fun saveText(context: Context, name: String, text: String, mime: String = "application/octet-stream") {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/TKPlay")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error(tx("Couldn't create the file.", "Dosya oluşturulamadı."))
        context.contentResolver.openOutputStream(uri).use { (it ?: error(tx("Couldn't write the file.", "Dosya yazılamadı."))).write(text.toByteArray()) }
    }

    fun exists(context: Context, uri: String): Boolean =
        runCatching { context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")!!.close() }.isSuccess

    fun delete(context: Context, uri: String): Boolean =
        runCatching { context.contentResolver.delete(Uri.parse(uri), null, null) }.isSuccess && !exists(context, uri)

    /** Drops tracks from the library whose file was deleted by another app. */
    suspend fun dropMissing(context: Context) = withContext(Dispatchers.IO) {
        if (MediaStore.VOLUME_EXTERNAL_PRIMARY !in MediaStore.getExternalVolumeNames(context)) return@withContext
        val gone = Store.now.library.filter { it.localUri != null && !exists(context, it.localUri) }.map { it.id }.toSet()
        if (gone.isNotEmpty()) Store.update { d -> d.copy(library = d.library.filterNot { it.id in gone }) }
    }

    /** After the app is removed and installed again, the old downloads in the TKPlay folder are recognized. */
    suspend fun adopt(context: Context) {
        val known = Store.now.library.mapNotNull { it.localUri }.toSet()
        val found = (device(context, Kind.AUDIO, "Music/TKPlay/") + device(context, Kind.VIDEO, "Movies/TKPlay/")).filter { it.localUri !in known }
        if (found.isNotEmpty()) Store.update { d -> d.copy(library = (d.library + found).distinctBy { it.id }.sortedByDescending { it.addedAt }) }
    }

    /** The music on the phone (without sounds shorter than 30 seconds and ringtones) or the videos. */
    suspend fun device(context: Context, kind: Kind, inside: String? = null): List<Track> = withContext(Dispatchers.IO) {
        val audio = kind == Kind.AUDIO
        val volume = MediaStore.VOLUME_EXTERNAL
        val base = if (audio) MediaStore.Audio.Media.getContentUri(volume) else MediaStore.Video.Media.getContentUri(volume)
        val cols = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.TITLE, MediaStore.MediaColumns.ARTIST, MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME,
        )
        val where = when {
            inside != null -> "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
            audio -> "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.MediaColumns.DURATION} >= 30000"
            else -> null
        }
        val out = ArrayList<Track>()
        context.contentResolver.query(base, cols, where, inside?.let { arrayOf("$it%") }, null)?.use { c ->
            while (c.moveToNext()) {
                val uri = ContentUris.withAppendedId(base, c.getLong(0)).toString()
                out += Track(
                    id = uri, title = c.getString(1) ?: c.getString(6) ?: tx("Untitled", "İsimsiz"),
                    artist = c.getString(2)?.takeUnless { it == MediaStore.UNKNOWN_STRING } ?: "",
                    seconds = c.getLong(3) / 1000, localUri = uri, kind = kind, addedAt = c.getLong(4) * 1000,
                    label = if (inside != null) c.getString(6).orEmpty().substringAfterLast('.', "").uppercase() else "",
                    folder = c.getString(5).orEmpty().trimEnd('/').let { if (inside != null) it.removePrefix(inside.trimEnd('/')).trim('/') else it.substringAfterLast('/') },
                )
            }
        }
        // Sorted here: Android 12 refuses "COLLATE LOCALIZED" in the query and the app closed.
        out.sortedWith(compareBy(java.text.Collator.getInstance()) { it.title })
    }
}
