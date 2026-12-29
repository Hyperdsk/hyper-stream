package com.lagradost.cloudstream4.desktop.download

import com.lagradost.cloudstream4.desktop.player.SubtitleCue
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Puts a downloaded video, its sound in every language and its subtitles into one Matroska (.mkv)
 * file, as they are, without converting anything. Written here because neither platform can: Android's
 * MediaMuxer takes neither text subtitles nor MPEG-TS, and VLC has no way to do it that keeps names.
 */
internal object MkvWriter {
    class Input(val file: File, val init: File? = null, val name: String? = null, val language: String? = null, val default: Boolean = false)

    class Subtitle(val name: String, val language: String?, val cues: List<SubtitleCue>)

    private class Source(val demuxer: TrackDemuxer, val input: Input) {
        /** Read ahead to learn the formats, and not written yet. */
        val ahead = ArrayDeque<Frame>()
        var shift = 0L
        val numbers = mutableMapOf<Int, Int>()

        fun peek(): Frame? {
            if (ahead.isEmpty() && demuxer.frames.hasNext()) ahead += demuxer.frames.next()
            return ahead.firstOrNull()
        }

        /** Reads until each stream has told its format. */
        fun prepare() {
            var bytes = 0L
            while (bytes < MAX_AHEAD && (ahead.size < 60 || demuxer.formats.size < (demuxer.streamCount ?: 1))) {
                if (!demuxer.frames.hasNext()) break
                demuxer.frames.next().let { ahead += it; bytes += it.data.size }
            }
            if (ahead.isEmpty() || demuxer.formats.size != demuxer.streamCount) throw UnsupportedStream("A track has nothing in it.")
        }
    }

    /**
     * Writes [out]. The first of [inputs] has the video; sound can be in it too. [check] is called
     * often and may throw to stop.
     */
    fun write(out: File, inputs: List<Input>, subtitles: List<Subtitle>, check: () -> Unit) {
        val sources = mutableListOf<Source>()
        try {
            inputs.forEach { sources += Source(TrackDemuxer.open(it.file, it.init), it) }
            sources.forEach { it.prepare() }
            if (sources[0].demuxer.formats.values.none { it.isVideo }) throw UnsupportedStream("There is no video.")
            align(sources)
            RandomAccessFile(out, "rw").use { file ->
                file.setLength(0)
                Output(file, sources, subtitles, check).write()
            }
        } finally {
            sources.forEach { it.demuxer.close() }
        }
    }

    /** Tracks normally share a clock. One that doesn't starts together with the video. The first to start is at 0. */
    private fun align(sources: List<Source>) {
        fun start(s: Source) = s.ahead.minOf { it.pts }
        val video = start(sources[0])
        sources.forEach { if (!it.demuxer.hasClock || kotlin.math.abs(start(it) - video) > 10_000_000) it.shift = video - start(it) }
        val zero = sources.minOf { start(it) + it.shift }
        sources.forEach { it.shift -= zero }
    }

    private class Output(val file: RandomAccessFile, val sources: List<Source>, val subtitles: List<Subtitle>, val check: () -> Unit) {
        private val cluster = ByteArrayOutputStream(1 shl 20)
        private var clusterTime = -1L
        private val cues = mutableListOf<Pair<Long, Long>>()
        private var videoTrack = 0
        private var lengthMs = 0L

        fun write() {
            file.write(element(0x1A45DFA3) {
                uint(0x4286, 1); uint(0x42F7, 1); uint(0x42F2, 4); uint(0x42F3, 8)
                string(0x4282, "matroska"); uint(0x4287, 4); uint(0x4285, 2)
            })
            file.write(id(0x18538067))
            val segmentSizeAt = file.filePointer
            file.write(ByteArray(8))
            val segment = file.filePointer
            // Room for the list of where everything is, known at the end
            file.write(void(SEEK_ROOM))
            val infoAt = file.filePointer - segment
            fun info() = element(0x1549A966) {
                uint(0x2AD7B1, 1_000_000)
                string(0x4D80, "Hyper Stream"); string(0x5741, "Hyper Stream")
                float(0x4489, lengthMs.toDouble())
            }
            file.write(info())
            val tracksAt = file.filePointer - segment
            file.write(tracks())

            val text = subtitles.flatMapIndexed { i, s -> s.cues.map { it to firstSubtitle + i } }.sortedBy { it.first.startMs }
            var nextText = 0
            var n = 0
            while (true) {
                if (n++ % 200 == 0) check()
                val source = sources.filter { it.peek() != null }.minByOrNull { it.peek()!!.dts + it.shift } ?: break
                val frame = source.ahead.removeFirst()
                val number = source.numbers[frame.stream] ?: throw UnsupportedStream("The stream's tracks change partway.")
                val ms = ((frame.pts + source.shift + 500) / 1000).coerceAtLeast(0)
                lengthMs = maxOf(lengthMs, ms + 1)
                val keyframe = number == videoTrack && frame.key
                if (clusterTime < 0 || keyframe || ms - clusterTime > 5_000 || cluster.size() > 16 shl 20) {
                    flush()
                    clusterTime = ms
                    if (keyframe) cues += ms to file.filePointer - segment
                }
                while (nextText < text.size && text[nextText].first.startMs <= clusterTime + 1_000) line(text[nextText++])
                val head = block(number, ms, if (frame.key) 0x80 else 0)
                cluster.write(id(0xA3)); cluster.write(size(head.size + frame.data.size.toLong()))
                cluster.write(head); cluster.write(frame.data)
            }
            // Lines after the last picture
            while (nextText < text.size) {
                if (text[nextText].first.startMs - clusterTime > 5_000) { flush(); clusterTime = text[nextText].first.startMs }
                line(text[nextText++])
            }
            flush()

            val cuesAt = file.filePointer - segment
            if (cues.isNotEmpty()) file.write(element(0x1C53BB6B) {
                for ((time, position) in cues) write(element(0xBB) {
                    uint(0xB3, time)
                    write(element(0xB7) { uint(0xF7, videoTrack.toLong()); uint(0xF1, position) })
                })
            })
            val end = file.filePointer
            file.seek(segmentSizeAt)
            file.write(1)
            for (shift in 48 downTo 0 step 8) file.write(((end - segment) shr shift).toInt())
            val seek = element(0x114D9B74) {
                for ((target, at) in listOfNotNull(0x1549A966L to infoAt, 0x1654AE6BL to tracksAt, (0x1C53BB6BL to cuesAt).takeIf { cues.isNotEmpty() })) {
                    write(element(0x4DBB) { binary(0x53AB, id(target)); uint(0x53AC, at) })
                }
            }
            file.write(seek)
            file.write(void(SEEK_ROOM - seek.size))
            file.write(info())
        }

        private var firstSubtitle = 0

        private fun tracks(): ByteArray = element(0x1654AE6B) {
            var number = 0
            val anyDefault = sources.any { it.input.default }
            var audioSeen = false
            for (source in sources) for ((stream, f) in source.demuxer.formats) {
                number++
                source.numbers[stream] = number
                if (f.isVideo) {
                    if (videoTrack != 0) throw UnsupportedStream("There are several videos.")
                    videoTrack = number
                }
                val default = f.isVideo || if (anyDefault) source.input.default else !audioSeen
                if (!f.isVideo) audioSeen = true
                val times = source.ahead.filter { it.stream == stream }.map { it.dts }.zipWithNext { a, b -> b - a }.filter { it > 0 }.sorted()
                track(number, if (f.isVideo) 1 else 2, default, source.input.name.takeIf { !f.isVideo }, (source.input.language ?: f.language).takeIf { !f.isVideo }, f.codecId, f.codecPrivate) {
                    if (f.isVideo) {
                        if (times.isNotEmpty()) uint(0x23E383, times[times.size / 2] * 1000)
                        write(element(0xE0) { uint(0xB0, f.width.toLong()); uint(0xBA, f.height.toLong()) })
                    } else write(element(0xE1) { float(0xB5, f.sampleRate.toDouble()); uint(0x9F, f.channels.toLong()) })
                }
            }
            firstSubtitle = number + 1
            // None is on by itself: players would show it even to those who don't want subtitles
            for (s in subtitles) track(++number, 0x11, false, s.name, s.language, "S_TEXT/UTF8", null) {}
        }

        private fun ByteArrayOutputStream.track(number: Int, type: Int, default: Boolean, name: String?, language: String?, codec: String, setup: ByteArray?, more: ByteArrayOutputStream.() -> Unit) =
            write(element(0xAE) {
                uint(0xD7, number.toLong()); uint(0x73C5, number.toLong()); uint(0x83, type.toLong())
                uint(0x88, if (default) 1 else 0); uint(0x9C, 0)
                name?.takeIf { it.isNotBlank() }?.let { string(0x536E, it) }
                val tag = language?.takeIf { it.isNotBlank() && it != "und" }
                string(0x22B59C, tag?.let(::threeLetters) ?: "und")
                string(0x86, codec)
                setup?.let { binary(0x63A2, it) }
                more()
            })

        private fun line(line: Pair<SubtitleCue, Int>) {
            val (cue, number) = line
            lengthMs = maxOf(lengthMs, cue.startMs)
            cluster.write(element(0xA0) {
                binary(0xA1, block(number, cue.startMs, 0) + cue.text.toByteArray())
                uint(0x9B, cue.endMs - cue.startMs)
            })
        }

        /** A block's track, time from the start of its cluster, and flags. */
        private fun block(number: Int, ms: Long, flags: Int): ByteArray {
            val time = (ms - clusterTime).coerceIn(-32768, 32767).toInt()
            return size(number.toLong()) + byteArrayOf((time shr 8).toByte(), time.toByte(), flags.toByte())
        }

        private fun flush() {
            if (cluster.size() == 0) return
            val time = element(0xE7, uintBytes(clusterTime))
            file.write(id(0x1F43B675)); file.write(size(time.size + cluster.size().toLong())); file.write(time)
            file.write(cluster.toByteArray())
            cluster.reset()
        }
    }

    private const val SEEK_ROOM = 128
    private const val MAX_AHEAD = 64L shl 20

    /** "hi", "hi-IN" and "hin" are all "hin" in the file. */
    private fun threeLetters(tag: String): String =
        tag.substringBefore('-').lowercase().let { l -> if (l.length == 2) runCatching { Locale(l).isO3Language }.getOrNull() else l }?.takeIf { it.length == 3 } ?: "und"

    // ---------- EBML ----------

    private fun id(id: Long): ByteArray = uintBytes(id)

    private fun uintBytes(v: Long): ByteArray {
        var n = 1
        while (n < 8 && v ushr (8 * n) != 0L) n++
        return ByteArray(n) { (v ushr (8 * (n - 1 - it))).toByte() }
    }

    /** A length: the number of leading zero bits says how many bytes it takes. */
    private fun size(v: Long): ByteArray {
        var n = 1
        while (v >= (1L shl (7 * n)) - 1) n++
        return ByteArray(n) { (v ushr (8 * (n - 1 - it))).toByte() }.also { it[0] = (it[0].toInt() or (0x80 shr (n - 1))).toByte() }
    }

    private fun element(id: Long, content: ByteArray) = id(id) + size(content.size.toLong()) + content
    private inline fun element(id: Long, content: ByteArrayOutputStream.() -> Unit) = element(id, ByteArrayOutputStream().apply(content).toByteArray())
    private fun ByteArrayOutputStream.binary(id: Long, v: ByteArray) = write(element(id, v))
    private fun ByteArrayOutputStream.uint(id: Long, v: Long) = binary(id, uintBytes(v))
    private fun ByteArrayOutputStream.string(id: Long, v: String) = binary(id, v.toByteArray())
    private fun ByteArrayOutputStream.float(id: Long, v: Double) = binary(id, java.nio.ByteBuffer.allocate(8).putDouble(v).array())

    /** Filler of [total] bytes, at least 2 and under 129. */
    private fun void(total: Int) = byteArrayOf(0xEC.toByte(), (0x80 or (total - 2)).toByte()) + ByteArray(total - 2)
}
