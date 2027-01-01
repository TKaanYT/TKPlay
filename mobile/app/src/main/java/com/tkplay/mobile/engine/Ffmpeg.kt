package com.tkplay.mobile.engine

import com.tkplay.mobile.data.tx
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.File

/** The FFmpeg inside the app (C, sped up with NEON): decoding, filters and encoding happen here. */
object Ffmpeg {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: Context

    /** Tests on the PC use their own ffmpeg. */
    internal var testBinary: String? = null

    fun init(context: Context) { app = context.applicationContext }

    private suspend fun <T> exec(args: List<String>, merge: Boolean, body: (Process) -> T): T {
        val builder = ProcessBuilder(listOf(testBinary ?: File(app.applicationInfo.nativeLibraryDir, "libffmpeg.so").path, "-hide_banner", "-nostdin", "-y") + args)
            .redirectErrorStream(merge)
        if (testBinary == null) {
            Engine.awaitReady()
            val packages = File(app.noBackupFilesDir, "youtubedl-android/packages")
            builder.environment()["LD_LIBRARY_PATH"] = "$packages/ffmpeg/usr/lib:$packages/python/usr/lib"
            builder.environment()["SSL_CERT_FILE"] = "$packages/python/usr/etc/tls/cert.pem"
            builder.environment()["TMPDIR"] = app.cacheDir.path
        }
        val p = withContext(Dispatchers.IO) { builder.start() }
        val work = scope.async { body(p) }
        // When the screen closes or the job is cancelled, the process dies too.
        try { return work.await() } finally { p.destroy() }
    }

    /** Runs it and returns its log. [onTime]: seconds processed. */
    suspend fun run(args: List<String>, onTime: ((Double) -> Unit)? = null): String {
        val progress = if (onTime == null) emptyList() else listOf("-progress", "pipe:1")
        val (code, log) = exec(listOf("-nostats") + progress + args, merge = true) { p ->
            val log = StringBuilder()
            p.inputStream.bufferedReader().forEachLine { line ->
                val at = if (line.startsWith("out_time_us=")) line.substring(12).trim().toLongOrNull() else null
                if (at != null) onTime?.invoke(at / 1e6) else log.appendLine(line)
            }
            p.waitFor() to log.toString()
        }
        check(code == 0) { explain(log) }
        return log
    }

    /** Reads the standard output as bytes (for short pieces). */
    suspend fun read(args: List<String>): ByteArray {
        val (code, out, err) = exec(listOf("-loglevel", "error") + args, merge = false) { p ->
            val err = StringBuilder()
            val reader = Thread { runCatching { p.errorStream.bufferedReader().forEachLine(err::appendLine) } }.apply { start() }
            val out = p.inputStream.readBytes()
            val code = p.waitFor()
            reader.join(500)
            Triple(code, out, err.toString())
        }
        check(code == 0) { explain(err) }
        return out
    }

    private fun explain(log: String): String = when {
        "No space left" in log -> tx("The phone is out of space.", "Telefonda yer kalmadı.")
        "403 Forbidden" in log || "access denied" in log -> tx("The site turned the request down for now. Try again in a few minutes.", "Site şu an isteği geri çevirdi. Birkaç dakika sonra tekrar dene.")
        "Failed to resolve" in log || "Network is unreachable" in log || "Connection timed out" in log -> tx("No internet. Check your connection.", "İnternete ulaşılamadı. Bağlantını kontrol et.")
        "does not contain any stream" in log || "matches no streams" in log -> tx("This file has no sound.", "Bu dosyada ses yok.")
        "Invalid data found" in log || "could not find codec" in log -> tx("Couldn't read this file. It may be damaged or in an unsupported format.", "Bu dosya okunamadı. Bozuk ya da desteklenmeyen bir biçim olabilir.")
        else -> tx("Couldn't process the file: ", "Dosya işlenemedi: ") + (log.lines().lastOrNull { it.isNotBlank() }?.trim()?.take(160) ?: tx("unknown error", "bilinmeyen hata"))
    }

    /** FFmpeg can't open content://: the file's path is used if it can be read, otherwise a temporary copy. */
    suspend fun <T> withFile(uri: String, block: suspend (String) -> T): T = withContext(Dispatchers.IO) {
        if (!uri.startsWith("content://")) return@withContext block(uri.removePrefix("file://"))
        val source = Uri.parse(uri)
        val path = runCatching {
            app.contentResolver.query(source, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        if (path != null && File(path).canRead()) return@withContext block(path)
        val copy = File.createTempFile("girdi", null, app.cacheDir)
        try {
            app.contentResolver.openInputStream(source).use { input ->
                copy.outputStream().use { (input ?: error(tx("Couldn't open the file.", "Dosya açılamadı."))).copyTo(it) }
            }
            block(copy.path)
        } finally {
            copy.delete()
        }
    }
}
