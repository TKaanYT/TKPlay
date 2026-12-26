package com.tkplay.mobile.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A subtitle line; times are in seconds. */
data class Cue(val start: Double, val end: Double, val text: String)

/** Reads and converts subtitles (the desktop's lyrics.rs). Repeats in YouTube's rolling two-line automatic subtitles are removed. */
object Captions {
    private val tag = Regex("<[^>]+>|\\{\\\\[^}]+\\}")
    private fun words(s: String) = s.split(Regex("\\s+")).filter { it.isNotEmpty() }
    private fun clean(line: String): String {
        var s = line.trim().replace(tag, "")
        for ((a, b) in listOf("&nbsp;" to " ", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'", "&lt;" to "<", "&gt;" to ">", "&amp;" to "&")) s = s.replace(a, b)
        return words(s).joinToString(" ")
    }

    private fun key(s: String) = words(s.lowercase()).joinToString(" ").trim { it.isWhitespace() || it in ",.!?;:\"'" }

    /** If the end of the previous line repeats at the start of this one (at least 2 words, 10 letters), it is dropped. */
    private fun dropOverlap(previous: String, current: String): String {
        val p = words(previous); val c = words(current)
        for (k in min(p.size, c.size) downTo 2) {
            val head = c.take(k)
            if (head.sumOf { it.length } + k - 1 < 10) continue
            if (p.takeLast(k).zip(head).all { (a, b) -> a.equals(b, true) }) return c.drop(k).joinToString(" ")
        }
        return current
    }

    private fun seconds(stamp: String): Double? {
        val parts = words(stamp).firstOrNull()?.replace(',', '.')?.split(':')?.map { it.toDoubleOrNull() ?: return null } ?: return null
        return if (parts.size in 2..3) parts.fold(0.0) { a, v -> a * 60 + v } else null
    }

    fun parse(raw: String): List<Cue> {
        val out = ArrayList<Cue>()
        var before = emptyList<String>()
        val lines = raw.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i++].trim()
            if ("-->" !in line) continue
            val start = seconds(line.substringBefore("-->")); val end = seconds(line.substringAfter("-->"))
            val text = ArrayList<String>()
            while (i < lines.size && lines[i].isNotBlank()) clean(lines[i++]).takeIf { it.isNotEmpty() }?.let(text::add)
            if (start == null || text.isEmpty()) continue
            val joined = before.joinToString(" "); val joinedKey = key(joined); val beforeKeys = before.map(::key)
            val previous = before
            before = text
            // Very short frames in between while the lines roll.
            if ((end ?: (start + 1)) - start <= 0.15 && text.all { key(it) in beforeKeys || (joined.isNotEmpty() && key(it) in joinedKey) }) continue
            val rest = text.dropWhile { val k = key(it); k in beforeKeys || (k.isNotEmpty() && joinedKey.endsWith(k)) }
            var s = rest.joinToString(" ")
            val last = out.lastOrNull(); val lastKey = last?.let { key(it.text) }.orEmpty()
            val grows = last != null && lastKey.isNotEmpty() && key(s).startsWith(lastKey) && abs(start - last.start) < 4.5
            if (rest.size == text.size && !grows && previous.isNotEmpty()) s = dropOverlap(joined, s)
            val k = key(s)
            if (k.isEmpty()) continue
            val until = end ?: -1.0
            // A line that grows word by word becomes one line; the same line isn't repeated.
            if (last != null && (grows || (lastKey == k && abs(start - last.start) < 3))) out[out.lastIndex] = last.copy(end = max(last.end, until), text = if (grows) s else last.text)
            else out += Cue(start, until, s)
        }
        return timed(out)
    }

    /** Fixes lines that overlap or have no end time. */
    private fun timed(cues: List<Cue>): List<Cue> {
        val sorted = cues.sortedBy { it.start }
        return sorted.mapIndexed { i, c ->
            val next = sorted.getOrNull(i + 1)?.start
            val end = if (c.end > c.start) min(c.end, next ?: c.end) else min(next ?: (c.start + 4.5), c.start + 5.5)
            c.copy(end = if (end - c.start > 8) c.start + 7 else end)
        }.filter { it.end > it.start + 0.05 }
    }

    private fun stamp(s: Double, dot: Char): String {
        val ms = Math.round(s * 1000)
        return "%02d:%02d:%02d%c%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, dot, ms % 1000)
    }

    fun srt(c: List<Cue>) = c.withIndex().joinToString("\n") { (i, q) -> "${i + 1}\n${stamp(q.start, ',')} --> ${stamp(q.end, ',')}\n${q.text}\n" }
    fun vtt(c: List<Cue>) = "WEBVTT\n\n" + c.joinToString("\n") { "${stamp(it.start, '.')} --> ${stamp(it.end, '.')}\n${it.text}\n" }
    fun text(c: List<Cue>) = c.joinToString("\n") { it.text }
    fun lrc(c: List<Cue>) = lrc(c.map { LyricLine((it.start * 1000).toLong(), it.text) })
    @JvmName("lrcLines")
    fun lrc(l: List<LyricLine>) = l.joinToString("\n") { "[%02d:%02d.%02d]%s".format(it.atMs / 60_000, it.atMs / 1000 % 60, it.atMs % 1000 / 10, it.text) }

    /** Reads the file's content by its type (.srt, .vtt, .lrc). */
    fun read(content: String): List<Cue> =
        if ("-->" in content) parse(content) else timed(LyricsApi.parseLrc(content).filter { it.text.isNotBlank() }.map { Cue(it.atMs / 1000.0, -1.0, it.text) })

    /** Looks for the video's subtitles in the order of [languages]; returns the first language found. */
    suspend fun fetch(context: Context, url: String, languages: List<String>): Pair<String, List<Cue>>? = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "altyazi/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            // If one language hits a rate limit, the others that were downloaded are still used.
            val failed = runCatching {
                Engine.run(
                    url, listOf(
                        "--no-playlist", "--no-warnings", "--skip-download", "--write-subs", "--write-auto-subs", "--sub-langs", languages.joinToString(","),
                        "--convert-subs", "srt", "-o", "${dir.path}/a.%(ext)s",
                    )
                )
            }.exceptionOrNull()
            if (failed is kotlinx.coroutines.CancellationException) throw failed
            languages.firstNotNullOfOrNull { l ->
                File(dir, "a.$l.srt").takeIf { it.exists() }?.let { parse(it.readText()) }?.takeIf { it.isNotEmpty() }?.let { l to it }
            } ?: if (failed != null) throw failed else null
        } finally {
            dir.deleteRecursively()
        }
    }
}
