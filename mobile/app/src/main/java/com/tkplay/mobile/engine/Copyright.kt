package com.tkplay.mobile.engine

import com.tkplay.mobile.data.tx
import com.tkplay.mobile.BuildConfig
import com.tkplay.mobile.data.Recognized
import com.tkplay.mobile.data.fold
import com.tkplay.mobile.data.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/**
 * Estimates from public sources how risky a recognized track is in a video (the desktop's copyright.rs).
 * Content ID's rules aren't public; the result is an estimate based on evidence, not a verdict.
 */
object Copyright {
    enum class Level { ALLOWED, NON_COMMERCIAL, CLAIM, BLOCK, UNKNOWN }
    enum class Tone { GOOD, BAD, INFO }
    data class Evidence(val tone: Tone, val text: String, val url: String? = null)
    data class Report(val track: Recognized, val level: Level, val evidence: List<Evidence>, val credit: String?)

    data class Signals(
        val commercial: Boolean = false, val major: Boolean = false, val permitted: Boolean = false, val nonCommercial: Boolean = false,
        val denied: Boolean = false, val others: Int = 0, val searchOk: Boolean = true,
    )

    fun decide(s: Signals): Level = when {
        s.denied -> Level.BLOCK
        s.permitted && !s.major -> if (s.nonCommercial) Level.NON_COMMERCIAL else Level.ALLOWED
        s.major && s.searchOk && s.others < 2 -> Level.BLOCK
        s.commercial -> Level.CLAIM
        else -> Level.UNKNOWN
    }

    /** Both texts must be [fold]ed; looks at whole word boundaries. */
    internal fun has(text: String, phrase: String) = phrase.isNotEmpty() && " $text ".contains(" $phrase ")
    private fun hasAny(text: String, phrases: List<String>) = phrases.any { has(text, it) }

    internal val VARIANTS = listOf("remix", "cover", "live", "slowed", "sped", "nightcore", "instrumental", "karaoke", "acoustic", "mashup", "hardstyle", "reverb")

    /** Permission for a remix/cover/live version doesn't cover the original recording; it must be the same version. */
    fun sameSong(title: String, candidate: String): Boolean {
        val base = title.split('(', '[').first().takeIf { fold(it).isNotEmpty() } ?: title
        val full = fold(title); val other = fold(candidate)
        return has(other, fold(base)) && VARIANTS.all { has(full, it) == has(other, it) }
    }

    fun artistParts(artist: String): List<String> =
        (listOf(artist) + artist.lowercase().split(",", "&", " feat. ", " ft. ", " x ", " / ")).map(::fold).filter { it.isNotEmpty() }.distinct()

    private val MAJORS = listOf(
        "sony music", "universal music", "umg", "umg recordings", "warner music", "warner records", "wmg", "wea", "columbia records", "rca", "rca records",
        "atlantic records", "atlantic recording", "capitol records", "interscope", "republic records", "def jam", "epic records", "island records", "parlophone",
        "polydor", "geffen", "emi", "elektra", "motown", "arista", "decca", "virgin records",
    )
    private val ALLOW = listOf(
        "free to use", "free for use", "creative commons", "cc by", "cc0", "you can use this song", "you can use this track", "you can use this music",
        "you can use this in your", "you can use my music", "can be used monetized", "use this song in your videos", "use this track in your videos",
        "use this music in your videos", "videolarinizda kullanabilirsiniz",
    )
    private val DENY = listOf(
        "not free to use", "not copyright free", "do not use this", "dont use this", "you cannot use", "you can not use", "you may not use", "without permission",
        "without my permission", "not allowed to use", "izinsiz kullan",
        // Setting music to a video counts as adapting it; an ND (no derivatives) license doesn't allow that.
        "cc by nd", "cc by nc nd", "no derivatives", "noderivatives",
    )
    private val NON_COMMERCIAL = listOf("non commercial", "noncommercial", "cc by nc", "personal use only", "non profit", "not for commercial", "do not monetize")

    // These lines talk about the picture or a sponsoring music library, not about the track.
    private val OFF_TOPIC = listOf(
        "image", "photo", "picture", "artwork", "footage", "wallpaper", "font", "epidemic", "artlist", "uppbeat", "soundstripe", "sound effects", "template",
    )

    data class Terms(val permission: String? = null, val nonCommercial: Boolean = false, val denied: String? = null)

    /** Reads the terms of use in the rights holder's own description. */
    fun readTerms(description: String): Terms {
        var t = Terms()
        for (line in description.lines()) {
            val f = fold(line)
            if (f.isEmpty() || hasAny(f, OFF_TOPIC)) continue
            val quote = line.trim().take(180)
            if (hasAny(f, DENY)) {
                // A ban on "re-uploading without permission" doesn't restrict using the track in a video.
                if (t.denied == null && "upload" !in f) t = t.copy(denied = quote)
            } else if (t.permission == null && hasAny(f, ALLOW)) t = t.copy(permission = quote)
            if (hasAny(f, NON_COMMERCIAL)) t = t.copy(nonCommercial = true)
        }
        return t
    }

    /** The lines "Provided to YouTube by X" and "℗ 2019 Y": distributor and owner of the recording. */
    fun readOwner(description: String): Pair<String?, String?> {
        val lines = description.lines().map { it.trim() }
        return lines.lastOrNull { it.startsWith("Provided to YouTube by ") }?.removePrefix("Provided to YouTube by ")?.trim() to
            lines.lastOrNull { it.startsWith("℗") }?.drop(1)?.trim()?.trimStart { it.isDigit() }?.trim()?.ifEmpty { null }
    }

    data class Upload(val id: String, val title: String, val owner: String, val verified: Boolean) {
        val url get() = "https://www.youtube.com/watch?v=$id"

        /** YouTube creates the "Artist - Topic" channels itself. */
        val auto get() = owner.endsWith(" - Topic")
        fun ownedBy(names: List<String>) = (verified || auto) && fold(owner.removeSuffix(" - Topic")) in names
    }

    internal fun collect(node: JsonElement, key: String, out: MutableList<JsonElement>) {
        when (node) {
            is JsonObject -> node.forEach { (k, v) -> if (k == key) out += v else collect(v, key, out) }
            is JsonArray -> node.forEach { collect(it, key, out) }
            else -> Unit
        }
    }

    private fun JsonElement?.obj(key: String) = (this as? JsonObject)?.get(key)
    private fun JsonElement?.list(key: String) = obj(key) as? JsonArray

    /** Null when there is no answer: not to be confused with "not found". */
    private suspend fun <T> attempt(block: suspend () -> T): T? = try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private suspend fun uploads(query: String): List<Upload>? = attempt {
        val nodes = ArrayList<JsonElement>().also { collect(YouTube.raw("search", "en") { put("query", query) }, "videoRenderer", it) }
        nodes.mapNotNull { v ->
            Upload(
                id = (v as? JsonObject)?.str("videoId") ?: return@mapNotNull null,
                title = v.obj("title").list("runs")?.joinToString("") { (it as? JsonObject)?.str("text").orEmpty() } ?: return@mapNotNull null,
                owner = (v.obj("ownerText").list("runs")?.firstOrNull() as? JsonObject)?.str("text") ?: return@mapNotNull null,
                verified = v["ownerBadges"]?.toString()?.contains("BADGE_STYLE_TYPE_VERIFIED") == true,
            )
        }
    }

    private suspend fun description(id: String): String? = attempt {
        val nodes = ArrayList<JsonElement>().also { collect(YouTube.raw("next", "en") { put("videoId", id) }, "attributedDescription", it) }
        (nodes.firstOrNull() as? JsonObject)?.str("content")
    }

    data class License(val name: String, val url: String)

    /** Wikimedia Commons hosts only freely licensed files. An error means the service didn't answer (not that there is no record). */
    private suspend fun openLicense(t: Recognized, artists: List<String>): Result<License?> {
        val url = "https://commons.wikimedia.org/w/api.php".toHttpUrl().newBuilder().apply {
            mapOf(
                "action" to "query", "format" to "json", "generator" to "search", "gsrnamespace" to "6", "gsrlimit" to "10", "gsrsearch" to "${t.title} ${t.artist}",
                "prop" to "imageinfo", "iiprop" to "extmetadata|url|mediatype", "iiextmetadatafilter" to "Artist|LicenseShortName",
            ).forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        // Commons search often returns "too busy" under load; it is retried after a short pause.
        repeat(4) { round ->
            if (round > 0) delay(1200)
            val raw = attempt {
                withContext(Dispatchers.IO) {
                    http.newCall(Request.Builder().url(url).header("User-Agent", "TKPlay/${BuildConfig.VERSION_NAME}").build()).execute().use { json.parseToJsonElement(it.body.string()) }
                }
            } as? JsonObject
            if (raw != null && raw["error"] == null) return Result.success(pickLicense(raw, t, artists))
        }
        return Result.failure(IllegalStateException())
    }

    internal fun pickLicense(raw: JsonObject, t: Recognized, artists: List<String>): License? =
        (raw["query"].obj("pages") as? JsonObject)?.values?.firstNotNullOfOrNull { page ->
            val info = page.list("imageinfo")?.firstOrNull() as? JsonObject
            val creator = (info.obj("extmetadata").obj("Artist") as? JsonObject)?.str("value")?.replace(Regex("<[^>]+>"), " ")?.let(::fold)
            val name = (info.obj("extmetadata").obj("LicenseShortName") as? JsonObject)?.str("value")
            val title = (page as? JsonObject)?.str("title")
            if (info?.str("mediatype") != "AUDIO" || creator !in artists || name == null || title == null || !sameSong(t.title, title)) null
            else License(name, info.str("descriptionurl").orEmpty())
        }

    suspend fun analyze(track: Recognized): Report = coroutineScope {
        val query = "${track.artist} ${track.title}"
        val artists = artistParts(track.artist)
        val general = async { uploads(query) }
        val provided = async { uploads("$query \"Provided to YouTube by\"") }
        val open = async { openLicense(track, artists) }

        val evidence = ArrayList<Evidence>()
        val searchOk = general.await() != null
        val found = (general.await().orEmpty() + provided.await().orEmpty()).distinctBy { it.id }.filter { sameSong(track.title, it.title) }
        // A label's own channel is a rights holder too (e.g. NoCopyrightSounds).
        val owners = artists + "nocopyrightsounds" + listOfNotNull(track.label?.let(::fold))
        val official = found.filter { it.ownedBy(owners) }.take(5)
        val texts = official.map { async { description(it.id) } }.awaitAll()

        val rights = ArrayList(listOfNotNull(track.label))
        var rightsUrl: String? = null
        var permission: Triple<String, String, String>? = null
        var denied = false; var nonCommercial = false
        official.zip(texts).forEach { (up, text) ->
            if (text == null) return@forEach
            val (provider, holder) = readOwner(text)
            for (name in listOfNotNull(provider, holder)) {
                rightsUrl = rightsUrl ?: up.url
                if (rights.none { fold(it) == fold(name) }) rights += name
            }
            if (up.auto) return@forEach
            val terms = readTerms(text)
            if (terms.denied != null) {
                denied = true
                evidence += Evidence(Tone.BAD, tx("${up.owner} restricts use: “${terms.denied}”", "${up.owner} kullanımı kısıtlıyor: “${terms.denied}”"), up.url)
            } else if (terms.permission != null && permission == null) {
                nonCommercial = nonCommercial || terms.nonCommercial
                permission = Triple(up.owner, terms.permission, up.url)
            }
        }
        permission?.let { (owner, quote, url) -> evidence += Evidence(Tone.GOOD, tx("$owner allows use: “$quote”", "$owner kullanıma izin veriyor: “$quote”"), url) }
        val license = open.await().getOrNull()
        if (license != null) evidence += Evidence(Tone.GOOD, tx("Open license record (Wikimedia Commons): ${license.name}", "Açık lisans kaydı (Wikimedia Commons): ${license.name}"), license.url)
        else if (open.await().isFailure && permission == null) evidence += Evidence(Tone.INFO, tx("The open license database didn't answer, so that check couldn't be done. Try again.", "Açık lisans veritabanı yanıt vermedi; o kontrol yapılamadı, tekrar dene."))

        val major = rights.any { hasAny(fold(it), MAJORS) }
        if (rights.isNotEmpty()) evidence += Evidence(
            if (major) Tone.BAD else Tone.INFO,
            tx("Rights holder / distributor: ", "Kayıt sahibi / dağıtımcı: ") + rights.take(4).joinToString(" · ") + if (major) tx(" (major record label)", " (büyük plak şirketi)") else "", rightsUrl,
        )
        val others = found.filter { !it.auto && !it.ownedBy(owners) }.map { fold(it.owner) }.distinct().size
        if (!searchOk) evidence += Evidence(Tone.INFO, tx("YouTube search didn't answer; the result may be incomplete. Try again.", "YouTube araması yanıt vermedi; sonuç eksik olabilir, tekrar dene."))
        else if (others >= 2) evidence += Evidence(
            Tone.INFO, tx("Videos with this track are online on at least $others other channels, so it is probably not fully blocked.", "En az $others başka kanalda bu parçayı içeren video yayında; büyük olasılıkla tamamen engellenmiyor."),
            "https://www.youtube.com/results".toHttpUrl().newBuilder().addQueryParameter("search_query", query).build().toString(),
        )
        val level = decide(
            Signals(rights.isNotEmpty(), major, permission != null || license != null, nonCommercial, denied, others, searchOk)
        )
        val credit = if (level == Level.ALLOWED || level == Level.NON_COMMERCIAL) "Music: ${track.artist} - ${track.title}\n${permission?.third ?: license?.url.orEmpty()}" else null
        Report(track, level, evidence, credit)
    }
}
