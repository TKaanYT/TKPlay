package com.tkplay.mobile.engine

import android.content.Context
import android.webkit.CookieManager
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

/** Turns the built-in browser's sign-in into the file yt-dlp reads. Only with the user's permission, and only for that site. */
object Cookies {
    fun export(context: Context, url: String): File? {
        val host = url.toHttpUrlOrNull()?.host ?: return null
        val site = host.split('.').let { p -> if (p.size > 2 && p[p.size - 2].length <= 3) p.takeLast(3) else p.takeLast(2) }.joinToString(".")
        val pairs = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()?.split(';')?.map { it.trim() }?.filter { '=' in it }.orEmpty()
        if (pairs.isEmpty()) return null
        val until = System.currentTimeMillis() / 1000 + 86_400
        return File.createTempFile("oturum", ".txt", context.cacheDir).apply {
            writeText("# Netscape HTTP Cookie File\n" + pairs.joinToString("") { ".$site\tTRUE\t/\tTRUE\t$until\t${it.substringBefore('=')}\t${it.substringAfter('=')}\n" })
        }
    }
}
