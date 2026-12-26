package com.tkplay.mobile.engine

import com.tkplay.mobile.data.tx
import com.tkplay.mobile.data.Recognized
import com.tkplay.mobile.data.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Makes a sound fingerprint and asks Shazam (the same calculation as the desktop's shazam.rs). */
object Shazam {
    const val RATE = 16_000
    const val SECONDS = 12
    private const val FRAME = 2048
    private const val HOP = 128
    private const val BINS = FRAME / 2 + 1
    private const val HISTORY = 256
    private const val PEAK_LAG = 45
    private const val REFERENCE_LAG = 48
    private val FREQUENCY_NEIGHBOURS = intArrayOf(2, 3, 6, 9)
    private val TIME_LAGS = intArrayOf(4, 7, 14, 21, 28, 35, 42).flatMap { listOf(REFERENCE_LAG - it, REFERENCE_LAG + it) }.toIntArray()

    class Peak(val frame: Int, val magnitude: Int, val bin: Int)

    class Fingerprint(val samples: Int, val bands: List<List<Peak>>) {
        val ms get() = (samples / RATE.toFloat() * 1000).toInt()

        fun encode(): ByteArray {
            val body = Bytes()
            bands.forEachIndexed { i, peaks ->
                if (peaks.isEmpty()) return@forEachIndexed
                val part = Bytes()
                var last = 0
                for (p in peaks) {
                    var delta = p.frame - last
                    if (delta >= 0xff) { part.u8(0xff); part.u32(p.frame); delta = 0 }
                    part.u8(delta); part.u16(p.magnitude); part.u16(p.bin)
                    last = p.frame
                }
                body.u32(0x60030040 + i); body.u32(part.size); body.write(part.toByteArray())
                while (body.size % 4 != 0) body.u8(0)
            }
            val length = body.size + 8
            val out = Bytes()
            for (w in longArrayOf(0xcafe2580, 0, length.toLong(), 0x94119c00, 0, 0, 0, 3L shl 27, 0, 0, samples + RATE * 24L / 100, 0x007c0000, 0x40000000, length.toLong()))
                out.u32(w.toInt())
            out.write(body.toByteArray())
            val bytes = out.toByteArray()
            val crc = CRC32().apply { update(bytes, 8, bytes.size - 8) }.value
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, crc.toInt())
            return bytes
        }
    }

    private class Bytes : java.io.ByteArrayOutputStream() {
        val size get() = count
        fun u8(v: Int) = write(v)
        fun u16(v: Int) { u8(v and 255); u8(v shr 8 and 255) }
        fun u32(v: Int) { u16(v and 0xffff); u16(v ushr 16) }
    }

    /** Brings the raw recording down to 16 kHz and raises a quiet one. */
    fun prepare(raw: ShortArray, rate: Int): ShortArray {
        check(raw.isNotEmpty()) { tx("The recording is empty.", "Ses kaydı boş.") }
        val mean = raw.sumOf { it / 32768.0 } / raw.size
        var x = DoubleArray(raw.size) { raw[it] / 32768.0 - mean }
        check(x.maxOf(::abs) >= 0.0008) { tx("Not enough sound. Hold the phone closer to it.", "Yeterli ses gelmiyor. Telefonu sese yaklaştır.") }
        if (rate != RATE) {
            if (rate > RATE) for (q in doubleArrayOf(0.5411961, 1.3065630)) lowPass(x, rate.toDouble(), min(7000.0, rate * 0.44), q)
            val ratio = rate / RATE.toDouble()
            x = DoubleArray((x.size / ratio).toInt()) { i ->
                val pos = i * ratio; val at = pos.toInt()
                val a = x[at]; val b = x.getOrElse(at + 1) { a }
                a + (b - a) * (pos - at)
            }
        }
        val rms = sqrt(x.sumOf { it * it } / max(1, x.size))
        val peak = x.maxOfOrNull(::abs) ?: 0.0
        var gain = 1.0
        if (rms > 1e-6 && peak > 1e-6) {
            gain = (0.18 / rms).coerceIn(0.25, 25.0)
            if (peak * gain > 0.92) gain = 0.92 / peak
        }
        return ShortArray(x.size) { Math.round((x[it] * gain).coerceIn(-1.0, 1.0) * 32767).toInt().toShort() }
    }

    private fun lowPass(x: DoubleArray, rate: Double, cutoff: Double, q: Double) {
        val w = 2 * PI * cutoff / rate
        val alpha = sin(w) / (2 * q); val a0 = 1 + alpha
        val b1 = (1 - cos(w)) / a0; val b0 = b1 / 2; val a1 = -2 * cos(w) / a0; val a2 = (1 - alpha) / a0
        var z1 = 0.0; var z2 = 0.0
        for (i in x.indices) {
            val y = b0 * x[i] + z1
            z1 = b1 * x[i] - a1 * y + z2
            z2 = b0 * x[i] - a2 * y
            x[i] = y
        }
    }

    fun fingerprint(samples: ShortArray): Fingerprint {
        val fft = Fft(FRAME)
        val window = FloatArray(FRAME) { sin(PI * (it + 1) / (FRAME + 1)).let { s -> s * s }.toFloat() }
        val power = Array(HISTORY) { FloatArray(BINS) }
        val spread = Array(HISTORY) { FloatArray(BINS) }
        val re = FloatArray(FRAME); val im = FloatArray(FRAME)
        val bands = List(4) { ArrayList<Peak>() }
        for (count in 1..samples.size / HOP) {
            fun slot(lag: Int) = (count + HISTORY - 1 - lag) % HISTORY
            val end = count * HOP
            for (i in 0 until FRAME) {
                val at = end - FRAME + i
                re[i] = if (at < 0) 0f else samples[at] * window[i]
                im[i] = 0f
            }
            fft.forward(re, im)
            val p = power[slot(0)]; val s = spread[slot(0)]
            for (b in 0 until BINS) p[b] = max((re[b] * re[b] + im[b] * im[b]) / 131072f, 1e-10f)
            for (b in 0 until BINS) s[b] = if (b < BINS - 2) max(p[b], max(p[b + 1], p[b + 2])) else p[b]
            for (lag in intArrayOf(1, 3, 6)) spread[slot(lag)].let { e -> for (b in 0 until BINS) if (s[b] > e[b]) e[b] = s[b] }
            if (count > PEAK_LAG) pick(power[slot(PEAK_LAG)], spread[slot(REFERENCE_LAG)], TIME_LAGS.map { spread[slot(it)] }, count - 1 - PEAK_LAG, bands)
        }
        return Fingerprint(samples.size, bands)
    }

    private fun pick(power: FloatArray, reference: FloatArray, around: List<FloatArray>, frame: Int, bands: List<MutableList<Peak>>) {
        for (bin in 10..1014) {
            val v = power[bin]; val below = bin - 1
            if (v < 1f / 64 || v < reference[below]) continue
            if (FREQUENCY_NEIGHBOURS.any { v <= reference[below - it] || v <= reference[below + it] }) continue
            if (around.any { v <= it[below] }) continue
            fun level(x: Float) = max(ln(x), 1f / 64) * 1477.3f + 6144f
            val mid = level(v); val lo = level(power[bin - 1]); val hi = level(power[bin + 1])
            val curve = mid * 2 - lo - hi
            val refined = if (abs(curve) < 1e-6) bin * 64 else (bin * 64 + ((hi - lo) * 32 / curve).toInt()).coerceIn(0, 0xffff)
            val band = when (refined * 125 / 1024) { in 250..519 -> 0; in 520..1449 -> 1; in 1450..3499 -> 2; in 3500..5500 -> 3; else -> continue }
            bands[band] += Peak(frame, mid.toInt().coerceIn(0, 0xffff), refined)
        }
    }

    private suspend fun ask(fp: Fingerprint): Recognized? = withContext(Dispatchers.IO) {
        fun id() = UUID.randomUUID().toString().uppercase()
        val body = buildJsonObject {
            put("timezone", "Europe/Paris")
            putJsonObject("signature") {
                put("uri", "data:audio/vnd.shazam.sig;base64," + java.util.Base64.getEncoder().encodeToString(fp.encode()))
                put("samplems", fp.ms)
            }
            put("timestamp", System.currentTimeMillis())
            putJsonObject("context") {}
            putJsonObject("geolocation") {}
        }.toString()
        val req = Request.Builder()
            .url(
                "https://amp.shazam.com/discovery/v5/en-US/GB/iphone/-/tag/${id()}/${id()}?sync=true&webv3=true&sampling=true&connected=" +
                    "&shazamapiversion=v3&sharehub=true&hubv5minorversion=v5.1&hidelb=true&video=v3"
            )
            .header("X-Shazam-Platform", "IPHONE").header("X-Shazam-AppVersion", "14.1.0")
            .header("Accept", "*/*").header("Accept-Language", "en-US")
            .header("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 6.0.1; SM-G920F Build/MMB29K)")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val text = http.newCall(req).execute().use {
            check(it.code != 429) { tx("Shazam's short-term limit was reached. Wait 15 seconds and try again.", "Shazam kısa süreli istek sınırına ulaştı. 15 saniye bekleyip tekrar dene.") }
            check(it.isSuccessful) { tx("Shazam didn't answer (HTTP ${it.code}).", "Shazam yanıt vermedi (HTTP ${it.code}).") }
            it.body.string()
        }
        read(json.parseToJsonElement(text) as JsonObject)
    }

    internal fun read(answer: JsonObject): Recognized? {
        val t = answer["track"] as? JsonObject ?: return null
        val sections = (t["sections"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val meta = sections.filter { it.str("type") == "SONG" }.flatMap { (it["metadata"] as? JsonArray).orEmpty() }.mapNotNull { it as? JsonObject }
            .associate { it.str("title")?.lowercase() to it.str("text") }
        val images = t["images"] as? JsonObject
        return Recognized(
            title = t.str("title") ?: tx("Unknown track", "Bilinmeyen parça"), artist = t.str("subtitle").orEmpty(),
            album = meta["album"], year = meta["released"], label = meta["label"],
            genre = (t["genres"] as? JsonObject)?.str("primary"),
            cover = images?.str("coverarthq") ?: images?.str("coverart"), link = t.str("url"),
            lyrics = sections.filter { it.str("type") == "LYRICS" }.flatMap { (it["text"] as? JsonArray).orEmpty() }.mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
            at = System.currentTimeMillis(),
        )
    }

    fun silent(x: ShortArray) = x.all { abs(it.toInt()) < 30 }

    /** Asks about the last 12 seconds of the recording. */
    suspend fun recognize(raw: ShortArray, rate: Int): Recognized? {
        val fp = withContext(Dispatchers.Default) {
            fingerprint(prepare(raw.copyOfRange(max(0, raw.size - rate * SECONDS), raw.size), rate))
        }
        return ask(fp)
    }

    /** [input]: a file path or an address FFmpeg can open. */
    suspend fun recognizeFile(input: String): Recognized? {
        val part = RATE * SECONDS
        var heard = false
        // In videos the music may start after talking; if nothing is found at the start, later parts are tried too.
        for ((start, length) in listOf(0 to 45, 90 to 12, 180 to 12)) {
            val bytes = try {
                Ffmpeg.read(listOf("-ss", "$start", "-i", input, "-t", "$length", "-vn", "-ac", "1", "-ar", "$RATE", "-f", "s16le", "pipe:1"))
            } catch (e: IllegalStateException) {
                if (start == 0) throw e else break
            }
            val pcm = ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
            if (pcm.size < RATE * 2) { check(start > 0) { tx("The file has no sound long enough to recognize.", "Dosyada tanınabilecek kadar uzun ses yok.") }; break }
            // First the middle of the section, then its start.
            for (from in listOf(max(0, pcm.size - part) / 2, 0).distinct()) {
                val slice = pcm.copyOfRange(from, min(pcm.size, from + part))
                if (silent(slice)) continue
                heard = true
                recognize(slice, RATE)?.let { return it }
            }
        }
        check(heard) { tx("No audible sound was found in the file.", "Dosyada duyulabilir ses bulunamadı.") }
        return null
    }
}
