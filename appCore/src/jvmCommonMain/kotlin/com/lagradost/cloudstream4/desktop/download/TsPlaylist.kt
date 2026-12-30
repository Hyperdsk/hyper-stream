package com.lagradost.cloudstream4.desktop.download

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.ceil

/**
 * An HLS download saved as one .ts file (its segments joined). A player seeks in such a file by
 * guessing a byte offset from the bitrate: it landed minutes off, and between keyframes, so the
 * picture froze for seconds while the sound played on. Indexed once into a local playlist with a
 * byte range per keyframe (each original segment starts with one), it seeks like an HLS package.
 */
internal object TsPlaylist {
    private const val PACKET = 188

    data class Segment(val offset: Long, val length: Long, val duration: Double)

    /** The playlist for [ts], written into [cacheDir] the first time. Null when the file can't be indexed. */
    fun forFile(ts: File, cacheDir: File): File? {
        val key = "${ts.absolutePath}|${ts.length()}|${ts.lastModified()}".hashCode().toUInt().toString(16)
        val out = File(cacheDir, "$key.m3u8")
        if (out.isFile) return out
        val segments = index(ts) ?: return null
        cacheDir.mkdirs()
        out.writeText(playlist(ts.toPath().toUri().toString(), segments))
        return out
    }

    /** Splits the file at every video keyframe the muxer flagged (random access indicator). */
    fun index(ts: File): List<Segment>? {
        val starts = mutableListOf<Long>()
        val times = mutableListOf<Double>()
        var videoPid = -1
        var lastPat = -1L
        var lastRaw = -1L
        var wrap = 0L
        var maxPts = Long.MIN_VALUE
        val p = ByteArray(PACKET)
        BufferedInputStream(FileInputStream(ts), 1 shl 20).use { input ->
            var pos = 0L
            while (input.readNBytes(p, 0, PACKET) == PACKET) {
                if (p[0] != 0x47.toByte()) return null
                val pid = ((p[1].toInt() and 0x1F) shl 8) or (p[2].toInt() and 0xFF)
                val unitStart = p[1].toInt() and 0x40 != 0
                val control = (p[3].toInt() shr 4) and 3
                if (pid == 0 && unitStart) lastPat = pos
                val s = if (control and 2 != 0) 5 + (p[4].toInt() and 0xFF) else 4
                if (unitStart && control and 1 != 0 && s + 14 <= PACKET &&
                    p[s] == 0.toByte() && p[s + 1] == 0.toByte() && p[s + 2] == 1.toByte() &&
                    (p[s + 3].toInt() and 0xF0) == 0xE0 && (videoPid < 0 || pid == videoPid)
                ) {
                    videoPid = pid
                    if (p[s + 7].toInt() and 0x80 != 0) {
                        val raw = pts(p, s + 9)
                        // 33-bit timestamps wrap about every 26 hours of stream time
                        if (lastRaw >= 0 && raw < lastRaw - (1L shl 32)) wrap += 1L shl 33
                        lastRaw = raw
                        val pts = raw + wrap
                        maxPts = maxOf(maxPts, pts)
                        val keyframe = control and 2 != 0 && p[4] != 0.toByte() && p[5].toInt() and 0x40 != 0
                        if (keyframe) {
                            // Cut before the segment's PAT/PMT so each range can be read on its own
                            val start = if (starts.isEmpty()) 0L else if (lastPat >= 0 && pos - lastPat <= 16L * PACKET) lastPat else pos
                            if (starts.isEmpty() || start > starts.last()) {
                                starts += start
                                times += pts / 90_000.0
                            }
                        }
                    }
                }
                pos += PACKET
            }
        }
        if (starts.size < 2) return null
        val end = ts.length()
        return starts.indices.map { i ->
            val next = starts.getOrNull(i + 1) ?: end
            val duration = if (i + 1 < times.size) times[i + 1] - times[i] else maxPts / 90_000.0 - times[i] + 0.04
            Segment(starts[i], next - starts[i], duration.coerceAtLeast(0.001))
        }
    }

    private fun pts(p: ByteArray, at: Int): Long {
        fun b(i: Int) = (p[at + i].toInt() and 0xFF).toLong()
        return ((b(0) shr 1) and 7 shl 30) or (b(1) shl 22) or ((b(2) shr 1) shl 15) or (b(3) shl 7) or (b(4) shr 1)
    }

    fun playlist(uri: String, segments: List<Segment>) = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:4")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXT-X-TARGETDURATION:${ceil(segments.maxOf { it.duration }).toInt().coerceAtLeast(1)}")
        appendLine("#EXT-X-MEDIA-SEQUENCE:0")
        for (s in segments) {
            appendLine("#EXTINF:${s.duration},")
            appendLine("#EXT-X-BYTERANGE:${s.length}@${s.offset}")
            appendLine(uri)
        }
        appendLine("#EXT-X-ENDLIST")
    }
}
