package com.tkplay.mobile.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val videoIdPattern = Regex("[A-Za-z0-9_-]{11}")

private fun bareHost(host: String) = host.removePrefix("www.").removePrefix("m.").removePrefix("mobile.").removePrefix("music.")

/** The video id in a YouTube link (watch, youtu.be, shorts, embed, live). */
fun youTubeId(url: String): String? {
    val u = url.trim().toHttpUrlOrNull() ?: return null
    val host = bareHost(u.host)
    val id = when {
        host == "youtu.be" -> u.pathSegments.firstOrNull()
        host != "youtube.com" && host != "youtube-nocookie.com" -> null
        u.pathSegments.firstOrNull() in listOf("shorts", "embed", "live") -> u.pathSegments.getOrNull(1)
        else -> u.queryParameter("v")
    }
    return id?.takeIf(videoIdPattern::matches)
}

/** A clip's link carries its times, so it isn't taken for the whole video. */
private val clipTimes = Regex("#t=[\\d.]+,[\\d.]+$")
fun isClip(url: String?) = url != null && clipTimes.containsMatchIn(url)
fun wholeLink(url: String) = url.replace(clipTimes, "")

/** Sharing extras (si, utm_…) and m./www. shouldn't make the same track download twice. */
fun linkKey(url: String): String {
    val clip = clipTimes.find(url)?.value.orEmpty()
    youTubeId(url)?.let { return "yt:$it$clip" }
    val u = url.trim().toHttpUrlOrNull() ?: return url.trim()
    val query = u.queryParameterNames.filterNot { it.startsWith("utm_") || it in setOf("si", "igsh", "igshid", "fbclid", "feature", "is_from_webapp", "sender_device", "_r", "_t") }
        .sorted().joinToString("&") { "$it=${u.queryParameter(it)}" }
    return bareHost(u.host) + u.encodedPath.trimEnd('/') + (if (query.isEmpty()) "" else "?$query") + clip
}
