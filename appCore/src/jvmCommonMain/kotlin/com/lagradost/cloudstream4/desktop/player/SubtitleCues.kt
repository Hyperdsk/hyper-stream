package com.lagradost.cloudstream4.desktop.player

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** One subtitle line or block. [text] keeps only <b>, <i> and <u>, everything else is taken out. */
data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String, val top: Boolean = false)

/**
 * A subtitle file read by the app, which draws it itself (see SubtitleOverlay), so its size, colour
 * and timing can change while the video plays, the same on every platform. The players only take
 * some of that, VLC when it starts. Files with a layout of their own (.ass) are left to the player.
 */
class SubtitleCues(cues: List<SubtitleCue>) {
    val cues: List<SubtitleCue> = cues.sortedBy { it.startMs }

    /** The latest end among a cue and those before it: how far back to look for ones still showing. */
    private val latestEnd = LongArray(this.cues.size).also { ends ->
        var latest = 0L
        this.cues.forEachIndexed { i, cue -> latest = maxOf(latest, cue.endMs); ends[i] = latest }
    }

    /** What shows at [ms], in the order it was written. */
    fun at(ms: Long): List<SubtitleCue> {
        var low = 0
        var high = cues.size
        while (low < high) {
            val mid = (low + high) / 2
            if (cues[mid].startMs <= ms) low = mid + 1 else high = mid
        }
        var i = low - 1
        val shown = ArrayList<SubtitleCue>(2)
        while (i >= 0 && latestEnd[i] > ms) {
            if (cues[i].endMs > ms) shown.add(0, cues[i])
            i--
        }
        return shown
    }

    companion object {
        private val TIMING = Regex("""((?:\d{1,3}:)?\d{1,2}:\d{2}[,.]\d{1,3})\s*-->\s*((?:\d{1,3}:)?\d{1,2}:\d{2}[,.]\d{1,3})(.*)""")

        /** Reads an .srt or .vtt file, or null for one the player should draw. [language] helps with files that aren't Unicode. */
        fun read(file: File, language: String? = null): SubtitleCues? {
            if (file.extension.lowercase() !in setOf("srt", "vtt")) return null
            return parse(decode(file.readBytes(), language))
        }

        internal fun parse(text: String): SubtitleCues? {
            val cues = mutableListOf<SubtitleCue>()
            var timing: MatchResult? = null
            val lines = mutableListOf<String>()
            fun finish() {
                val match = timing ?: return
                timing = null
                val start = millis(match.groupValues[1])
                val end = millis(match.groupValues[2])
                val raw = lines.joinToString("\n").trim()
                lines.clear()
                val body = clean(raw)
                if (body.isNotEmpty() && end > start) cues += SubtitleCue(start, end, body, isTop(raw, match.groupValues[3]))
            }
            val all = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
            all.forEachIndexed { i, line ->
                val match = if ("-->" in line) TIMING.find(line) else null
                when {
                    match != null -> {
                        // The number above the times belongs to this cue, not to the text before it
                        if (timing != null && lines.lastOrNull()?.trim()?.toIntOrNull() != null) lines.removeAt(lines.lastIndex)
                        finish()
                        timing = match
                    }
                    timing == null -> Unit
                    // A blank line ends a cue, unless the text goes on after it (some files have blank lines inside)
                    line.isBlank() -> {
                        val next = all.drop(i + 1).firstOrNull { it.isNotBlank() }
                        if (next == null || next.trim().toIntOrNull() != null || "-->" in next || text.startsWith("WEBVTT") || text.startsWith("\uFEFFWEBVTT")) finish()
                        else lines += ""
                    }
                    else -> lines += line
                }
            }
            finish()
            return SubtitleCues(cues).takeIf { cues.isNotEmpty() }
        }

        private fun millis(time: String): Long {
            val (clock, fraction) = time.replace(',', '.').split('.', limit = 2)
            val seconds = clock.split(':').fold(0L) { total, part -> total * 60 + part.toLong() }
            return seconds * 1000 + fraction.padEnd(3, '0').take(3).toLong()
        }

        /** {\an7} to {\an9} in .srt files, or a WebVTT line in the upper half, puts text at the top of the picture. */
        private fun isTop(raw: String, settings: String): Boolean {
            if (Regex("""\{\\an?[789]\}""").containsMatchIn(raw)) return true
            val line = Regex("""\bline:(-?\d+(?:\.\d+)?)(%?)""").find(settings) ?: return false
            val at = line.groupValues[1].toDouble()
            return if (line.groupValues[2] == "%") at < 40 else at in 0.0..5.0
        }

        private fun clean(raw: String): String = raw
            .replace(Regex("""\{\\[^}]*\}"""), "")
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            .replace("\\N", "\n").replace("\\h", " ")
            .replace(Regex("""</?(?!/?[biu]>)[a-zA-Z0-9:][^<>]*>""", RegexOption.IGNORE_CASE)) { m -> if (m.value.matches(Regex("</?[biuBIU]>"))) m.value.lowercase() else "" }
            .replace("&nbsp;", " ").replace("&lrm;", "\u200E").replace("&rlm;", "\u200F").replace("&quot;", "\"").replace("&#39;", "'")
            .lines().joinToString("\n") { it.trim() }.trim()

        /** Older subtitle files use their region's own encoding, and don't say which. */
        private fun decode(bytes: ByteArray, language: String?): String {
            runCatching {
                return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            }
            val name = language.orEmpty().lowercase()
            val charset = when {
                listOf("arab", "urdu", "pers", "farsi").any { it in name } -> "windows-1256"
                listOf("russ", "bulg", "ukr", "serb").any { it in name } -> "windows-1251"
                listOf("polish", "czech", "hung", "roman", "croat", "slov").any { it in name } -> "windows-1250"
                "greek" in name -> "windows-1253"
                "turk" in name -> "windows-1254"
                "hebr" in name -> "windows-1255"
                else -> "windows-1252"
            }
            return String(bytes, runCatching { Charset.forName(charset) }.getOrDefault(Charsets.ISO_8859_1))
        }
    }
}
