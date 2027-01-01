package com.tkplay.mobile.data

import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.roundToLong

@Serializable
enum class Kind { AUDIO, VIDEO }

/** One song/video: online ([webUrl]) or a file on the phone ([localUri]). */
@Serializable
data class Track(
    val id: String,
    val title: String,
    val artist: String = "",
    val seconds: Long = 0,
    val thumb: String? = null,
    val webUrl: String? = null,
    val localUri: String? = null,
    val kind: Kind = Kind.AUDIO,
    val label: String = "",
    val addedAt: Long = 0,
    /** Streams caught in the browser don't open without the address of the page they came from. */
    val referer: String? = null,
    /** The folder of the file on the phone. */
    val folder: String = "",
) {
    val isLocal get() = localUri != null

    /** The same track gets the same key, however its link is written. */
    val key: String get() = webUrl?.let(::linkKey) ?: id

    /** The version that isn't downloaded: to play it online. */
    fun online(kind: Kind = this.kind) = copy(id = "web:$webUrl", localUri = null, kind = kind, label = "")
}

/** A part of a video, in seconds. */
@Serializable
data class Clip(val from: Double, val to: Double) {
    val length get() = to - from

    /** The track this part is saved as: "Song (1:05–1:12)". */
    fun of(t: Track) = t.copy(
        title = "${t.title} (${short(from)}–${short(to)})", seconds = length.roundToLong().coerceAtLeast(1),
        webUrl = t.webUrl?.let { String.format(Locale.US, "%s#t=%.1f,%.1f", wholeLink(it), from, to) },
    )

    companion object {
        /** 65.5 → "1:05.5" */
        fun clock(t: Double): String {
            val tenths = (t * 10).roundToLong()
            val s = tenths / 10
            return (if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) else String.format(Locale.US, "%d:%02d", s / 60, s % 60)) + ".${tenths % 10}"
        }
        private fun short(t: Double) = clock(t).removeSuffix(".0")
    }
}

@Serializable
data class Playlist(val id: String, val name: String, val tracks: List<Track> = emptyList())

/** A saved online list, played without downloading. */
@Serializable
data class OnlineList(val id: String, val name: String, val url: String, val count: Int, val thumb: String? = null)

@Serializable
enum class Aspect(private val en: String, val w: Int = 0, val h: Int = 0, private val tr: String = en) {
    ORIGINAL("Original", tr = "Orijinal"), WIDE("16:9", 16, 9), TALL("9:16 Shorts", 9, 16), CLASSIC("4:3", 4, 3), SQUARE("1:1 Square", 1, 1, "1:1 Kare"), CINEMA("21:9", 21, 9), CUSTOM("Custom", tr = "Özel");

    val label get() = tx(en, tr)
}

@Serializable
enum class Fit(private val en: String, private val tr: String) {
    CROP("Crop to fill", "Kırp ve doldur"), PAD("Black bars", "Siyah şerit"), STRETCH("Stretch", "Esnet");

    val label get() = tx(en, tr)
}

/** The format of one download; the last choices are ready for the next one. */
@Serializable
data class DlOptions(
    val audioFormat: String = "mp3",
    val audioBitrate: Int = 320,
    val videoHeight: Int = 720,
    val container: String = "mp4",
    /** The codecs inside a video: h264, h265, vp9, av1 and aac, opus, mp3; "auto" keeps what the site gives. */
    val videoCodec: String = "auto",
    val soundCodec: String = "auto",
    val aspect: Aspect = Aspect.ORIGINAL,
    val fit: Fit = Fit.CROP,
    val customWidth: Int = 1080,
    val customHeight: Int = 1080,
    val subtitles: Boolean = false,
    val cover: Boolean = true,
    val tags: Boolean = true,
    /** The folder under Music/TKPlay (the list's name when a list is downloaded). */
    val folder: String = "",
)

/** The player's equalizer. [gains] are the bands in dB, [bass] and [wide] 0–100. */
@Serializable
data class Eq(
    val on: Boolean = false,
    val gains: List<Float> = List(10) { 0f },
    val bass: Int = 0,
    val wide: Int = 0,
    /** The last setting made by hand; trying a preset doesn't lose it. */
    val custom: List<Float>? = null,
)

@Serializable
enum class Background(private val en: String, private val tr: String) {
    GLOW("Theme glow", "Tema parıltısı"), ART("Tensura night", "Tensura gecesi"), SOLID("Solid color", "Düz renk"), IMAGE("Your picture", "Kendi görselin");

    val label get() = tx(en, tr)
}

@Serializable
data class Settings(
    /** "auto" (the phone's language), "en" or "tr". */
    val language: String = "auto",
    val theme: String = "ciel-tempest",
    val amoled: Boolean = false,
    val background: Background = Background.GLOW,
    val solidColor: Long = 0xFF10131C,
    val backgroundImage: String? = null,
    val blur: Int = 0,
    val dim: Int = 45,
    val cardOpacity: Int = 100,
    /** Corner rounding: 0 sharp, 1 balanced, 2 soft. */
    val corners: Int = 1,
    /** Row density: 0 compact, 1 normal, 2 roomy. */
    val density: Int = 1,
    val showCovers: Boolean = true,
    val streamHeight: Int = 480,
    /** The music goes on when another app plays a video. */
    val mixAudio: Boolean = true,
    val wifiOnly: Boolean = false,
    val parallel: Int = 2,
    val retries: Int = 2,
    /** KB/s; 0 is unlimited. */
    val speedLimit: Int = 0,
    val watchClipboard: Boolean = true,
    val useBrowserLogin: Boolean = false,
    /** New versions are looked for and downloaded by themselves, over Wi-Fi. */
    val autoUpdate: Boolean = true,
    val download: DlOptions = DlOptions(),
    val eq: Eq = Eq(),
)

@Serializable
enum class DlStatus { QUEUED, RUNNING, SAVING, PAUSED, FAILED }

@Serializable
data class Download(
    val id: String,
    val track: Track,
    val kind: Kind,
    val options: DlOptions = DlOptions(),
    val status: DlStatus = DlStatus.QUEUED,
    val progress: Float = 0f,
    val detail: String = "",
    /** Only this part of the video is downloaded. */
    val clip: Clip? = null,
)

/** The paired PC. [sealedKey] is the device key encrypted with the Android Keystore. */
@Serializable
data class PairedPc(
    val hostId: String,
    val name: String,
    val address: String,
    val deviceId: String,
    val sealedKey: String,
)

@Serializable
data class Bookmark(val name: String, val url: String)

/** The user's own script/style added to the browser (like the desktop's extensions). */
@Serializable
data class UserScript(val id: String, val name: String, val match: String = "*", val js: String = "", val css: String = "", val enabled: Boolean = true)

@Serializable
data class BrowserData(
    val engine: String = "google",
    val shield: Boolean = true,
    val cleanWeb: Boolean = true,
    val bookmarks: List<Bookmark> = emptyList(),
    val scripts: List<UserScript> = emptyList(),
    val openTabs: List<Bookmark> = emptyList(),
    val blocked: Long = 0,
)

/** A music finder result (the desktop's RecognizedTrack). */
@Serializable
data class Recognized(
    val title: String,
    val artist: String,
    val album: String? = null,
    val year: String? = null,
    val genre: String? = null,
    val label: String? = null,
    val cover: String? = null,
    val link: String? = null,
    val lyrics: List<String> = emptyList(),
    val at: Long = 0,
) {
    val query get() = if (artist.isBlank()) title else "$artist - $title"
}

@Serializable
data class AppData(
    val library: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val online: List<OnlineList> = emptyList(),
    val downloads: List<Download> = emptyList(),
    val searches: List<String> = emptyList(),
    val favorites: List<Track> = emptyList(),
    /** Track key → how many times it was played. */
    val plays: Map<String, Int> = emptyMap(),
    val recognized: List<Recognized> = emptyList(),
    val browser: BrowserData = BrowserData(),
    val settings: Settings = Settings(),
    val pc: PairedPc? = null,
    val deviceId: String = "",
    val engineCheckedAt: Long = 0,
)

fun formatTime(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60)
    else "%d:%02d".format(s / 60, s % 60)
}

/** Lower case, plain Latin, only letters/digits: "Şımarık (Live)" → "simarik live". */
fun fold(s: String): String = buildString {
    for (ch in s.lowercase(java.util.Locale.ROOT)) when (ch) {
        in '\u0300'..'\u036f', '\'', '’' -> Unit
        'ı', 'í', 'î' -> append('i')
        'ş' -> append('s')
        'ğ' -> append('g')
        'ü', 'ú', 'û' -> append('u')
        'ö', 'ó', 'ô' -> append('o')
        'ç' -> append('c')
        'á', 'â', 'à', 'ä' -> append('a')
        'é', 'è', 'ê', 'ë' -> append('e')
        'ñ' -> append('n')
        else -> append(if (ch.isLetterOrDigit()) ch else ' ')
    }
}.trim().split(Regex("\\s+")).joinToString(" ")
