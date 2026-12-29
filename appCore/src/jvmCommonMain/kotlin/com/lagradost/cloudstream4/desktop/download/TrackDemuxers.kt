package com.lagradost.cloudstream4.desktop.download

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile

/** One encoded picture or stretch of sound. Times are in microseconds, on the stream's own clock. */
internal class Frame(val stream: Int, val pts: Long, val dts: Long, val key: Boolean, val data: ByteArray)

/** What a Matroska file says about a track, besides its name. */
internal class StreamFormat(
    val codecId: String,
    val codecPrivate: ByteArray? = null,
    val width: Int = 0,
    val height: Int = 0,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    val language: String? = null,
) {
    val isVideo: Boolean get() = codecId.startsWith("V_")
}

/** Something about a stream that can't be put into one file. The download then stays as it came. */
internal class UnsupportedStream(message: String) : IOException(message)

/** Reads the frames out of a downloaded track. [formats] fills in while [frames] is read, by stream number. */
internal interface TrackDemuxer : Closeable {
    val formats: Map<Int, StreamFormat>

    /** How many streams there are in all, once known. [formats] has each when its first frame came. */
    val streamCount: Int?
    val frames: Iterator<Frame>

    /** False when the file says nothing about when it plays, so its start is the video's. */
    val hasClock: Boolean get() = true

    companion object {
        /** [init] is the separate setup part of a fragmented MP4 stream. */
        fun open(file: File, init: File? = null): TrackDemuxer {
            if (init != null) return Mp4Demuxer(file, init)
            val head = ByteArray(12)
            DataInputStream(FileInputStream(file)).use { it.readFully(head) }
            return when {
                head[0] == 0x47.toByte() -> TsDemuxer(file)
                String(head, 4, 4, Charsets.ISO_8859_1) in setOf("ftyp", "styp", "moov", "moof", "sidx") -> Mp4Demuxer(file, null)
                (head[0] == 0xFF.toByte() && head[1].toInt() and 0xF6 == 0xF0) || String(head, 0, 3, Charsets.ISO_8859_1) == "ID3" -> AdtsDemuxer(file)
                else -> throw UnsupportedStream("Unknown kind of track.")
            }
        }
    }
}

/**
 * Keeps a stream's times going up. They start over after an advert or when MPEG-TS's 33-bit clock
 * runs out: the part after a jump goes on from where the one before it ended.
 */
private class Timeline {
    private var offset = 0L
    private var last: Long? = null

    fun next(time: Long): Long {
        val before = last
        if (before != null && kotlin.math.abs(time + offset - before) > MAX_JUMP_US) offset = before + 40_000 - time
        return (time + offset).also { last = it }
    }

    private companion object { const val MAX_JUMP_US = 10_000_000L }
}

private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
private fun ByteArray.u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
private fun ByteArray.u32(i: Int) = (u16(i).toLong() shl 16) or u16(i + 2).toLong()
private fun ByteArray.u64(i: Int) = (u32(i) shl 32) or u32(i + 4)

// ---------- MPEG-TS ----------

internal class TsDemuxer(file: File) : TrackDemuxer {
    private val input = BufferedInputStream(FileInputStream(file), 1 shl 20)
    override val formats = sortedMapOf<Int, StreamFormat>()
    override val streamCount: Int? get() = pids.size.takeIf { it > 0 }
    override val frames: Iterator<Frame> = iterator { read() }

    private enum class Codec { H264, Hevc, Aac, Ac3, Eac3 }

    private class Pid(val index: Int, val codec: Codec, val language: String?) {
        val buffer = ByteArrayOutputStream()
        var started = false
        var pts = -1L
        var dts = -1L
        var key = false
        val timeline = Timeline()
        val parameterSets = linkedMapOf<Int, MutableList<ByteArray>>()

        /** Sound left over from the packet before: a frame can go on into the next one. */
        var rest = ByteArray(0)
        var nextTime = -1L
    }

    private val pids = linkedMapOf<Int, Pid>()

    override fun close() = input.close()

    private suspend fun SequenceScope<Frame>.read() {
        var pmtPid = -1
        val p = ByteArray(188)
        while (nextPacket(p)) {
            val pid = p.u16(1) and 0x1FFF
            val unitStart = p.u8(1) and 0x40 != 0
            val control = (p.u8(3) shr 4) and 3
            if (p.u8(3) and 0xC0 != 0) throw UnsupportedStream("The stream is scrambled.")
            if (control and 1 == 0) continue
            val at = if (control and 2 != 0) 5 + p.u8(4) else 4
            if (at >= 188) continue
            when {
                pid == 0 && unitStart -> pmtPid = programTable(p, at + 1 + p.u8(at))
                pid == pmtPid && unitStart -> streams(p, at + 1 + p.u8(at))
                else -> {
                    val s = pids[pid] ?: continue
                    val randomAccess = control and 2 != 0 && p.u8(4) > 0 && p.u8(5) and 0x40 != 0
                    if (unitStart) startUnit(s, p, at, randomAccess) else if (s.started) s.buffer.write(p, at, 188 - at)
                }
            }
        }
        pids.values.forEach { flush(it) }
    }

    /** The next packet, looking for the sync byte again after anything that isn't one. */
    private fun nextPacket(p: ByteArray): Boolean {
        while (true) {
            input.mark(1 shl 16)
            if (input.readNBytesCompat(p) < 188) return false
            if (p[0] == 0x47.toByte()) return true
            input.reset()
            input.read()
        }
    }

    private fun programTable(p: ByteArray, at: Int): Int {
        val end = at + 3 + (p.u16(at + 1) and 0xFFF) - 4
        var i = at + 8
        while (i + 4 <= end) {
            if (p.u16(i) != 0) return p.u16(i + 2) and 0x1FFF
            i += 4
        }
        throw UnsupportedStream("The stream lists no program.")
    }

    private fun streams(p: ByteArray, at: Int) {
        val end = at + 3 + (p.u16(at + 1) and 0xFFF) - 4
        if (end > 188) throw UnsupportedStream("The stream's track list is too long.")
        var i = at + 12 + (p.u16(at + 10) and 0xFFF)
        val first = pids.isEmpty()
        while (i + 5 <= end) {
            val type = p.u8(i)
            val pid = p.u16(i + 1) and 0x1FFF
            val infoEnd = i + 5 + (p.u16(i + 3) and 0xFFF)
            val descriptors = mutableMapOf<Int, String>()
            var d = i + 5
            while (d + 2 <= infoEnd) {
                descriptors[p.u8(d)] = String(p, d + 2, p.u8(d + 1), Charsets.ISO_8859_1)
                d += 2 + p.u8(d + 1)
            }
            i = infoEnd
            val codec = when (type) {
                0x1B -> Codec.H264
                0x24 -> Codec.Hevc
                0x0F -> Codec.Aac
                0x81 -> Codec.Ac3
                0x87 -> Codec.Eac3
                0x06 -> when {
                    0x6A in descriptors || descriptors[5] == "AC-3" -> Codec.Ac3
                    0x7A in descriptors || descriptors[5] == "EAC3" -> Codec.Eac3
                    descriptors[5] == "HEVC" -> Codec.Hevc
                    0x56 in descriptors || 0x59 in descriptors || descriptors[5] == "ID3 " -> null
                    else -> throw UnsupportedStream("A track's format isn't known.")
                }
                // Timed metadata, sections and adverts' markers: nothing to see or hear
                0x05, 0x0B, 0x0C, 0x0D, 0x15, 0x86 -> null
                else -> throw UnsupportedStream("A track's format (0x${type.toString(16)}) can't be put in one file.")
            } ?: continue
            val known = pids[pid]
            if (known == null && !first) throw UnsupportedStream("The stream's tracks change partway.")
            if (known != null && known.codec != codec) throw UnsupportedStream("The stream's format changes partway.")
            if (known == null) pids[pid] = Pid(pids.size, codec, descriptors[0x0A]?.take(3))
        }
    }

    private suspend fun SequenceScope<Frame>.startUnit(s: Pid, p: ByteArray, at: Int, randomAccess: Boolean) {
        if (at + 9 > 188 || p[at] != 0.toByte() || p[at + 1] != 0.toByte() || p[at + 2] != 1.toByte()) return
        val flags = p.u8(at + 7)
        val body = at + 9 + p.u8(at + 8)
        // No time of its own: it carries on the picture before it
        if (flags and 0x80 != 0) {
            flush(s)
            s.pts = time(p, at + 9)
            s.dts = if (flags and 0x40 != 0) time(p, at + 14) else s.pts
            s.key = randomAccess
            s.started = true
        }
        if (s.started && body < 188) s.buffer.write(p, body, 188 - body)
    }

    private fun time(p: ByteArray, at: Int): Long =
        ((p.u8(at).toLong() shr 1) and 7 shl 30) or (p.u8(at + 1).toLong() shl 22) or ((p.u8(at + 2).toLong() shr 1) shl 15) or
            (p.u8(at + 3).toLong() shl 7) or (p.u8(at + 4).toLong() shr 1)

    private suspend fun SequenceScope<Frame>.flush(s: Pid) {
        if (!s.started || s.buffer.size() == 0) return
        val unit = s.buffer.toByteArray()
        s.buffer.reset()
        val dts = s.timeline.next(s.dts * 100 / 9)
        // The clock can run out between the two
        val ahead = (s.pts - s.dts) and ((1L shl 33) - 1)
        val pts = dts + (if (ahead < 1L shl 32) ahead else 0) * 100 / 9
        when (s.codec) {
            Codec.H264, Codec.Hevc -> picture(s, unit, pts, dts)
            else -> sound(s, unit, pts)
        }
    }

    private suspend fun SequenceScope<Frame>.picture(s: Pid, unit: ByteArray, pts: Long, dts: Long) {
        val hevc = s.codec == Codec.Hevc
        val out = ByteArrayOutputStream(unit.size + 64)
        var key = s.key
        var delimiters = 0
        for ((from, to) in nalUnits(unit)) {
            val type = if (hevc) (unit.u8(from) shr 1) and 0x3F else unit.u8(from) and 0x1F
            if (type == (if (hevc) 35 else 9)) {
                if (++delimiters > 1) throw UnsupportedStream("Several pictures share a packet.")
                continue
            }
            if (if (hevc) type in 16..21 else type == 5) key = true
            if (s.index !in formats && (if (hevc) type in 32..34 else type == 7 || type == 8)) {
                val nal = unit.copyOfRange(from, to)
                s.parameterSets.getOrPut(type) { mutableListOf() }.let { list -> if (list.none { it.contentEquals(nal) }) list += nal }
            }
            val size = to - from
            out.write(size ushr 24); out.write(size ushr 16); out.write(size ushr 8); out.write(size)
            out.write(unit, from, size)
        }
        if (s.index !in formats) {
            val config = if (hevc) CodecSetup.hevc(s.parameterSets) else CodecSetup.h264(s.parameterSets)
            // Pictures before the first setup can't be decoded by anything
            formats[s.index] = config ?: return
        }
        if (out.size() > 0) yield(Frame(s.index, pts, dts, key, out.toByteArray()))
    }

    private suspend fun SequenceScope<Frame>.sound(s: Pid, unit: ByteArray, pts: Long) {
        val data = s.rest + unit
        // The time is that of the first frame starting in this packet
        var ownFrom = s.rest.size
        if (s.rest.isEmpty() || s.nextTime < 0) { s.nextTime = pts; ownFrom = 0 }
        var i = 0
        while (true) {
            val f = SoundFrame.at(data, i, s.codec == Codec.Aac)
            if (f == null) {
                // Damaged: on to the next byte. Not enough data yet: keep it for the next packet
                if (data.size - i < SoundFrame.HEADER) break
                i++
                continue
            }
            if (i + f.size > data.size) break
            if (i >= ownFrom && ownFrom > 0) { s.nextTime = pts; ownFrom = 0 }
            if (s.index !in formats) formats[s.index] = f.format(s.language)
            // A frame of extra channels belongs to the one before it, and takes no time
            var end = i + f.size
            if (s.codec == Codec.Eac3) {
                while (true) {
                    val more = SoundFrame.at(data, end, false) ?: break
                    if (!more.dependent || end + more.size > data.size) break
                    end += more.size
                }
            }
            yield(Frame(s.index, s.nextTime, s.nextTime, true, data.copyOfRange(i + f.header, end)))
            s.nextTime += f.samples * 1_000_000L / f.sampleRate
            i = end
        }
        s.rest = data.copyOfRange(i, data.size)
    }

    /** Where each NAL unit is, without the start codes between them. */
    private fun nalUnits(b: ByteArray): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        var from = -1
        fun end(at: Int) {
            var to = at
            while (to > from && b[to - 1] == 0.toByte()) to--
            if (from in 0 until to) out += from to to
        }
        var i = 0
        while (i + 2 < b.size) {
            if (b[i + 2] > 1) i += 3
            else if (b[i] == 0.toByte() && b[i + 1] == 0.toByte() && b[i + 2] == 1.toByte()) {
                if (from >= 0) end(i)
                from = i + 3
                i += 3
            } else i++
        }
        if (from >= 0) end(b.size)
        return out
    }
}

/** InputStream.readNBytes needs Android 13. */
private fun java.io.InputStream.readNBytesCompat(b: ByteArray): Int {
    var n = 0
    while (n < b.size) {
        val r = read(b, n, b.size - n)
        if (r < 0) break
        n += r
    }
    return n
}

/** The header of an AAC (ADTS), AC-3 or E-AC-3 frame. */
private class SoundFrame(
    private val codecId: String,
    val size: Int,
    /** Bytes at the start a Matroska file leaves out. */
    val header: Int,
    val samples: Int,
    val sampleRate: Int,
    private val channels: Int,
    val dependent: Boolean = false,
    private val setup: ByteArray? = null,
) {
    fun format(language: String?) = StreamFormat(codecId, setup, sampleRate = sampleRate, channels = channels, language = language)

    companion object {
        const val HEADER = 9
        private val AAC_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
        private val AC3_RATES = intArrayOf(48000, 44100, 32000)
        private val AC3_BITRATES = intArrayOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 448, 512, 576, 640)
        private val AC3_CHANNELS = intArrayOf(2, 1, 2, 3, 3, 4, 4, 5)

        fun at(b: ByteArray, i: Int, aac: Boolean): SoundFrame? {
            if (i + HEADER > b.size) return null
            return if (aac) adts(b, i) else ac3(b, i)
        }

        private fun adts(b: ByteArray, i: Int): SoundFrame? {
            if (b.u8(i) != 0xFF || b.u8(i + 1) and 0xF6 != 0xF0) return null
            val header = if (b.u8(i + 1) and 1 == 0) 9 else 7
            val profile = b.u8(i + 2) shr 6
            val rate = (b.u8(i + 2) shr 2) and 15
            val channels = ((b.u8(i + 2) and 1) shl 2) or (b.u8(i + 3) shr 6)
            val size = ((b.u8(i + 3) and 3) shl 11) or (b.u8(i + 4) shl 3) or (b.u8(i + 5) shr 5)
            if (rate >= AAC_RATES.size || size <= header) return null
            if (channels == 0) throw UnsupportedStream("The sound's channels aren't listed.")
            val setup = ((profile + 1) shl 11) or (rate shl 7) or (channels shl 3)
            return SoundFrame(
                "A_AAC", size, header, 1024 * ((b.u8(i + 6) and 3) + 1), AAC_RATES[rate], if (channels == 7) 8 else channels,
                setup = byteArrayOf((setup shr 8).toByte(), setup.toByte()),
            )
        }

        private fun ac3(b: ByteArray, i: Int): SoundFrame? {
            if (b.u16(i) != 0x0B77) return null
            val version = b.u8(i + 5) shr 3
            if (version > 10) {
                val size = ((b.u16(i + 2) and 0x7FF) + 1) * 2
                val rate = b.u8(i + 4) shr 6
                val blocks = if (rate == 3) 6 else intArrayOf(1, 2, 3, 6)[(b.u8(i + 4) shr 4) and 3]
                val hz = if (rate == 3) AC3_RATES.getOrNull((b.u8(i + 4) shr 4) and 3)?.div(2) ?: return null else AC3_RATES[rate]
                val channels = AC3_CHANNELS[(b.u8(i + 4) shr 1) and 7] + (b.u8(i + 4) and 1)
                return SoundFrame("A_EAC3", size, 0, blocks * 256, hz, channels, dependent = b.u8(i + 2) shr 6 == 1)
            }
            val rate = b.u8(i + 4) shr 6
            val code = b.u8(i + 4) and 63
            val kbps = AC3_BITRATES.getOrNull(code shr 1) ?: return null
            val size = when (rate) {
                0 -> kbps * 4
                1 -> (320 * kbps / 147 + (code and 1)) * 2
                2 -> kbps * 6
                else -> return null
            }
            val mode = b.u8(i + 6) shr 5
            // The low-frequency flag comes after two-bit fields only some modes have
            var bit = 3
            if (mode and 1 != 0 && mode != 1) bit += 2
            if (mode and 4 != 0) bit += 2
            if (mode == 2) bit += 2
            val lfe = (b.u16(i + 6) shr (15 - bit)) and 1
            return SoundFrame("A_AC3", size, 0, 1536, AC3_RATES[rate], AC3_CHANNELS[mode] + lfe)
        }
    }
}

/** Plain AAC segments joined together, each starting with an ID3 tag that says its time. */
internal class AdtsDemuxer(file: File) : TrackDemuxer {
    private val input = DataInputStream(BufferedInputStream(FileInputStream(file), 1 shl 18))
    override val formats = sortedMapOf<Int, StreamFormat>()
    override val streamCount = 1
    override var hasClock = false
        private set
    override val frames: Iterator<Frame> = iterator {
        val timeline = Timeline()
        var time = 0L
        val head = ByteArray(10)
        while (true) {
            input.mark(16)
            if (input.readNBytesCompat(head) < 10) break
            if (String(head, 0, 3, Charsets.ISO_8859_1) == "ID3") {
                val size = (6..9).fold(0) { n, i -> (n shl 7) or (head.u8(i) and 0x7F) }
                if (size > 1 shl 20) throw UnsupportedStream("The sound's tag is too long.")
                val tag = ByteArray(size)
                input.readFully(tag)
                val at = String(tag, Charsets.ISO_8859_1).indexOf(TIMESTAMP)
                if (at >= 0 && at + TIMESTAMP.length + 8 <= size) {
                    time = (tag.u64(at + TIMESTAMP.length) and ((1L shl 33) - 1)) * 100 / 9
                    hasClock = true
                }
                continue
            }
            input.reset()
            val f = SoundFrame.at(head, 0, aac = true)
            if (f == null) {
                input.read()
                continue
            }
            val data = ByteArray(f.size)
            if (input.readNBytesCompat(data) < f.size) break
            if (formats.isEmpty()) formats[0] = f.format(null)
            val t = timeline.next(time)
            yield(Frame(0, t, t, true, data.copyOfRange(f.header, f.size)))
            time += f.samples * 1_000_000L / f.sampleRate
        }
    }

    override fun close() = input.close()

    private companion object { const val TIMESTAMP = "com.apple.streaming.transportStreamTimestamp\u0000" }
}

// ---------- Fragmented MP4 ----------

internal class Mp4Demuxer(file: File, private val init: File?) : TrackDemuxer {
    private val media = RandomAccessFile(file, "r")
    override val formats = sortedMapOf<Int, StreamFormat>()
    override val streamCount: Int? get() = tracks.size.takeIf { it > 0 }
    override val frames: Iterator<Frame> = iterator {
        init?.let { f -> RandomAccessFile(f, "r").use { r -> boxes(r) { type, at, size -> if (type == "moov") setup(r.bytes(at, size)) } } }
        var pos = 0L
        val end = media.length()
        while (pos + 8 <= end) {
            val (type, header, size) = boxAt(media, pos, end)
            if (type == "moov") setup(media.bytes(pos + header, size - header))
            if (type == "moof") fragment(media.bytes(pos + header, size - header), pos)
            pos += size
        }
    }

    private class Track(val index: Int, val timescale: Long, val shift: Long) {
        var defaultDuration = 0L
        var defaultSize = 0L
        var defaultFlags = 0L
        var nextTime = 0L
        val timeline = Timeline()
    }

    private val tracks = linkedMapOf<Long, Track>()
    private var known: ByteArray? = null

    override fun close() = media.close()

    private fun RandomAccessFile.bytes(at: Long, size: Long): ByteArray {
        if (size > 64L shl 20) throw UnsupportedStream("A part of the file is too large.")
        return ByteArray(size.toInt()).also { seek(at); readFully(it) }
    }

    /** Type, header size and whole size of the box at [pos]. */
    private fun boxAt(r: RandomAccessFile, pos: Long, end: Long): Triple<String, Long, Long> {
        val h = r.bytes(pos, minOf(16L, end - pos))
        val short = h.u32(0)
        val size = when (short) { 0L -> end - pos; 1L -> h.u64(8); else -> short }
        if (size < 8 || pos + size > end) throw UnsupportedStream("The file is damaged.")
        return Triple(String(h, 4, 4, Charsets.ISO_8859_1), if (short == 1L) 16L else 8L, size)
    }

    private inline fun boxes(r: RandomAccessFile, block: (String, Long, Long) -> Unit) {
        var pos = 0L
        while (pos + 8 <= r.length()) {
            val (type, header, size) = boxAt(r, pos, r.length())
            block(type, pos + header, size - header)
            pos += size
        }
    }

    /** The boxes inside [b] from [from] to [to]: type, start and end of what they hold. */
    private fun children(b: ByteArray, from: Int = 0, to: Int = b.size): List<Triple<String, Int, Int>> = buildList {
        var i = from
        while (i + 8 <= to) {
            val size = b.u32(i).toInt()
            if (size < 8 || i + size > to) break
            add(Triple(String(b, i + 4, 4, Charsets.ISO_8859_1), i + 8, i + size))
            i += size
        }
    }

    private fun List<Triple<String, Int, Int>>.first(type: String) =
        firstOrNull { it.first == type } ?: throw UnsupportedStream("The file has no $type.")

    private fun setup(b: ByteArray) {
        known?.let { if (it.contentEquals(b)) return else throw UnsupportedStream("The stream's format changes partway.") }
        known = b
        val top = children(b)
        val movieScale = top.firstOrNull { it.first == "mvhd" }?.let { (_, at, _) -> b.u32(at + if (b.u8(at) == 1) 20 else 12) } ?: 1000
        for ((_, from, to) in top.filter { it.first == "trak" }) {
            val trak = children(b, from, to)
            val tkhd = trak.first("tkhd").second
            val id = b.u32(tkhd + if (b.u8(tkhd) == 1) 20 else 12)
            val mdia = trak.first("mdia").let { children(b, it.second, it.third) }
            val handler = String(b, mdia.first("hdlr").second + 8, 4, Charsets.ISO_8859_1)
            if (handler != "vide" && handler != "soun") continue
            val mdhd = mdia.first("mdhd").second
            val long = b.u8(mdhd) == 1
            val timescale = b.u32(mdhd + if (long) 20 else 12)
            val code = b.u16(mdhd + if (long) 32 else 20)
            val language = if (code == 0) null else listOf(10, 5, 0).map { ((code shr it) and 31) + 0x60 }.joinToString("") { it.toChar().toString() }
            var shift = 0L
            trak.firstOrNull { it.first == "edts" }?.let { edts ->
                children(b, edts.second, edts.third).firstOrNull { it.first == "elst" }?.second?.let { at ->
                    val wide = b.u8(at) == 1
                    var i = at + 8
                    for (n in 0 until b.u32(at + 4)) {
                        val duration = if (wide) b.u64(i) else b.u32(i)
                        val start = if (wide) b.u64(i + 8) else b.u32(i + 4).toInt().toLong()
                        i += if (wide) 20 else 12
                        // An empty edit starts the track later, another one leaves out its beginning
                        if (start == -1L) shift += duration * timescale / movieScale else { shift -= start; break }
                    }
                }
            }
            val stbl = mdia.first("minf").let { children(b, it.second, it.third) }.first("stbl").let { children(b, it.second, it.third) }
            val stsd = stbl.first("stsd")
            val entry = children(b, stsd.second + 8, stsd.third).firstOrNull() ?: throw UnsupportedStream("A track has no format.")
            val index = tracks.size
            formats[index] = if (handler == "vide") video(b, entry) else audio(b, entry, language)
            tracks[id] = Track(index, timescale, shift)
        }
        top.firstOrNull { it.first == "mvex" }?.let { mvex ->
            children(b, mvex.second, mvex.third).filter { it.first == "trex" }.forEach { (_, at, _) ->
                tracks[b.u32(at + 4)]?.apply { defaultDuration = b.u32(at + 12); defaultSize = b.u32(at + 16); defaultFlags = b.u32(at + 20) }
            }
        }
    }

    private fun video(b: ByteArray, entry: Triple<String, Int, Int>): StreamFormat {
        val (type, at, end) = entry
        val inside = children(b, at + 78, end)
        fun config(name: String) = inside.first(name).let { b.copyOfRange(it.second, it.third) }
        // Dolby Vision without an ordinary picture under it shows wrong colours if it isn't marked as such
        inside.firstOrNull { it.first == "dvcC" }?.let { if (b.u8(it.second + 2) shr 1 == 5) throw UnsupportedStream("Dolby Vision profile 5 can't be put in one file.") }
        val (codec, setup) = when (type) {
            "avc1", "avc3" -> "V_MPEG4/ISO/AVC" to config("avcC")
            "hvc1", "hev1", "dvh1", "dvhe" -> "V_MPEGH/ISO/HEVC" to config("hvcC")
            "av01" -> "V_AV1" to config("av1C")
            "vp09" -> "V_VP9" to null
            else -> throw UnsupportedStream("The picture's format ($type) can't be put in one file.")
        }
        return StreamFormat(codec, setup, width = b.u16(at + 24), height = b.u16(at + 26))
    }

    private fun audio(b: ByteArray, entry: Triple<String, Int, Int>, language: String?): StreamFormat {
        val (type, at, end) = entry
        val channels = b.u16(at + 16)
        val rate = b.u16(at + 24)
        val codec = when (type) {
            "mp4a" -> {
                val esds = children(b, at + 28, end).first("esds")
                return StreamFormat("A_AAC", aacSetup(b, esds.second + 4, esds.third), sampleRate = rate, channels = channels, language = language)
            }
            "ac-3" -> "A_AC3"
            "ec-3" -> "A_EAC3"
            else -> throw UnsupportedStream("The sound's format ($type) can't be put in one file.")
        }
        return StreamFormat(codec, sampleRate = rate, channels = channels, language = language)
    }

    /** The decoder setup inside an esds box's nested descriptors. */
    private fun aacSetup(b: ByteArray, from: Int, to: Int): ByteArray {
        var i = from
        while (i < to) {
            val tag = b.u8(i++)
            var size = 0
            do { val c = b.u8(i++); size = (size shl 7) or (c and 0x7F) } while (c and 0x80 != 0)
            when (tag) {
                3 -> {
                    val flags = b.u8(i + 2)
                    i += 3
                    if (flags and 0x80 != 0) i += 2
                    if (flags and 0x40 != 0) i += 1 + b.u8(i)
                    if (flags and 0x20 != 0) i += 2
                }
                4 -> {
                    if (b.u8(i) !in setOf(0x40, 0x67)) throw UnsupportedStream("The sound isn't AAC.")
                    i += 13
                }
                5 -> return b.copyOfRange(i, i + size)
                else -> i += size
            }
        }
        throw UnsupportedStream("The sound has no setup.")
    }

    private suspend fun SequenceScope<Frame>.fragment(b: ByteArray, moofAt: Long) {
        class Sample(val track: Track, val at: Long, val size: Int, val dts: Long, val pts: Long, val key: Boolean)

        val samples = mutableListOf<Sample>()
        for ((_, from, to) in children(b).filter { it.first == "traf" }) {
            val traf = children(b, from, to)
            var i = traf.first("tfhd").second
            val flags = b.u32(i).toInt()
            val track = tracks[b.u32(i + 4)] ?: continue
            i += 8
            if (flags and 1 != 0) throw UnsupportedStream("The file's parts say where they were in another file.")
            if (flags and 2 != 0) i += 4
            val duration = if (flags and 8 != 0) b.u32(i).also { i += 4 } else track.defaultDuration
            val size = if (flags and 0x10 != 0) b.u32(i).also { i += 4 } else track.defaultSize
            val sampleFlags = if (flags and 0x20 != 0) b.u32(i) else track.defaultFlags
            traf.firstOrNull { it.first == "tfdt" }?.second?.let { track.nextTime = if (b.u8(it) == 1) b.u64(it + 4) else b.u32(it + 4) }
            var at = moofAt
            for ((_, start, _) in traf.filter { it.first == "trun" }) {
                val run = b.u32(start).toInt()
                val count = b.u32(start + 4).toInt()
                i = start + 8
                if (run and 1 != 0) { at = moofAt + b.u32(i).toInt(); i += 4 }
                val firstFlags = if (run and 4 != 0) b.u32(i).also { i += 4 } else null
                repeat(count) { n ->
                    val d = if (run and 0x100 != 0) b.u32(i).also { i += 4 } else duration
                    val s = if (run and 0x200 != 0) b.u32(i).also { i += 4 } else size
                    val own = if (run and 0x400 != 0) b.u32(i).also { i += 4 } else sampleFlags
                    val f = if (n == 0 && firstFlags != null) firstFlags else own
                    val later = if (run and 0x800 != 0) b.u32(i).toInt().also { i += 4 } else 0
                    samples += Sample(track, at, s.toInt(), track.nextTime, track.nextTime + later, f and 0x10000 == 0L)
                    at += s
                    track.nextTime += d
                }
            }
        }
        // Tracks sharing a fragment: in the order they play, not one track after the other
        for (s in samples.sortedBy { it.dts * 1_000_000 / it.track.timescale }) {
            fun us(t: Long) = t * 1_000_000 / s.track.timescale
            val dts = s.track.timeline.next(us(s.dts + s.track.shift))
            yield(Frame(s.track.index, dts + us(s.pts - s.dts), dts, s.key || !formats.getValue(s.track.index).isVideo, media.bytes(s.at, s.size.toLong())))
        }
    }
}

// ---------- Codec setup from MPEG-TS, which has it inside the picture data ----------

internal object CodecSetup {
    private class Bits(nal: ByteArray, from: Int) {
        // A 3 after two zeros only keeps the data from looking like a start code
        private val b = ByteArrayOutputStream().also { out ->
            var zeros = 0
            for (i in from until nal.size) {
                if (zeros >= 2 && nal[i] == 3.toByte()) { zeros = 0; continue }
                zeros = if (nal[i] == 0.toByte()) zeros + 1 else 0
                out.write(nal[i].toInt())
            }
        }.toByteArray()
        private var at = 0
        fun bit() = ((b[at shr 3].toInt() shr (7 - (at and 7))) and 1).also { at++ }
        fun bits(n: Int) = (0 until n).fold(0) { v, _ -> (v shl 1) or bit() }
        fun skip(n: Int) { at += n }
        fun bytes(from: Int, count: Int) = b.copyOfRange(from, from + count)
        fun ue(): Int {
            var zeros = 0
            while (bit() == 0) if (++zeros > 31) throw UnsupportedStream("The picture's setup is damaged.")
            return (1 shl zeros) - 1 + bits(zeros)
        }
        fun se() = ue().let { if (it and 1 == 1) (it + 1) / 2 else -it / 2 }
    }

    private fun ByteArrayOutputStream.sized(nal: ByteArray) { write(nal.size shr 8); write(nal.size); write(nal) }

    /** Null until both sets came. */
    fun h264(sets: Map<Int, List<ByteArray>>): StreamFormat? {
        val sps = sets[7] ?: return null
        val pps = sets[8] ?: return null
        val first = sps[0]
        val r = Bits(first, 1)
        val profile = r.bits(8)
        r.skip(16)
        r.ue()
        var chroma = 1
        var luma = 0
        var chromaDepth = 0
        val high = profile in setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)
        if (high) {
            chroma = r.ue()
            if (chroma == 3) r.skip(1)
            luma = r.ue()
            chromaDepth = r.ue()
            r.skip(1)
            if (r.bit() == 1) repeat(if (chroma != 3) 8 else 12) { n ->
                if (r.bit() == 1) {
                    var last = 8
                    var next = 8
                    repeat(if (n < 6) 16 else 64) {
                        if (next != 0) next = (last + r.se() + 256) % 256
                        if (next != 0) last = next
                    }
                }
            }
        }
        r.ue()
        when (r.ue()) {
            0 -> r.ue()
            1 -> { r.skip(1); r.se(); r.se(); repeat(r.ue()) { r.se() } }
        }
        r.ue()
        r.skip(1)
        var width = (r.ue() + 1) * 16
        val mapUnits = r.ue() + 1
        val framesOnly = r.bit()
        var height = (2 - framesOnly) * mapUnits * 16
        if (framesOnly == 0) r.skip(1)
        r.skip(1)
        if (r.bit() == 1) {
            val x = if (chroma == 1 || chroma == 2) 2 else 1
            val y = (if (chroma == 1) 2 else 1) * (2 - framesOnly)
            width -= (r.ue() + r.ue()) * x
            height -= (r.ue() + r.ue()) * y
        }
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(1, first[1], first[2], first[3], 0xFF.toByte(), (0xE0 or sps.size).toByte()))
        sps.forEach { out.sized(it) }
        out.write(pps.size)
        pps.forEach { out.sized(it) }
        if (profile in setOf(100, 110, 122, 144, 244)) out.write(byteArrayOf((0xFC or chroma).toByte(), (0xF8 or luma).toByte(), (0xF8 or chromaDepth).toByte(), 0))
        return StreamFormat("V_MPEG4/ISO/AVC", out.toByteArray(), width, height)
    }

    /** Null until all three sets came. */
    fun hevc(sets: Map<Int, List<ByteArray>>): StreamFormat? {
        if (listOf(32, 33, 34).any { it !in sets }) return null
        val r = Bits(sets.getValue(33)[0], 2)
        r.skip(4)
        val subLayers = r.bits(3)
        val nested = r.bit()
        val profile = r.bytes(1, 12)
        r.skip(96)
        val present = (0 until subLayers).map { r.bit() to r.bit() }
        if (subLayers > 0) r.skip((8 - subLayers) * 2)
        present.forEach { (p, l) -> r.skip(p * 88 + l * 8) }
        r.ue()
        val chroma = r.ue()
        if (chroma == 3) r.skip(1)
        var width = r.ue()
        var height = r.ue()
        if (r.bit() == 1) {
            width -= (r.ue() + r.ue()) * (if (chroma == 1 || chroma == 2) 2 else 1)
            height -= (r.ue() + r.ue()) * (if (chroma == 1) 2 else 1)
        }
        val luma = r.ue()
        val chromaDepth = r.ue()
        val out = ByteArrayOutputStream()
        out.write(1)
        out.write(profile)
        out.write(byteArrayOf(0xF0.toByte(), 0, 0xFC.toByte(), (0xFC or chroma).toByte(), (0xF8 or luma).toByte(), (0xF8 or chromaDepth).toByte(), 0, 0))
        out.write(((subLayers + 1) shl 3) or (nested shl 2) or 3)
        out.write(3)
        for (type in 32..34) {
            val list = sets.getValue(type)
            out.write(0x80 or type)
            out.write(list.size shr 8); out.write(list.size)
            list.forEach { out.sized(it) }
        }
        return StreamFormat("V_MPEGH/ISO/HEVC", out.toByteArray(), width, height)
    }
}
