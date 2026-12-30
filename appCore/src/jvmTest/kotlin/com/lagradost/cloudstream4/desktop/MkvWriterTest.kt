package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.download.DownloadTracks
import com.lagradost.cloudstream4.desktop.download.MkvWriter
import com.lagradost.cloudstream4.desktop.player.SubtitleCue
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Downloads put into one .mkv. The clips are 6 seconds long, 24 pictures a second. */
class MkvWriterTest {
    private fun clip(name: String): File {
        val file = Files.createTempFile("cs-clip", name).toFile().apply { deleteOnExit() }
        file.writeBytes(checkNotNull(javaClass.getResourceAsStream("/mkv/$name")).readBytes())
        return file
    }

    private class Element(val id: Long, val at: Int, val data: ByteArray) {
        fun number() = data.fold(0L) { n, b -> (n shl 8) or (b.toLong() and 0xFF) }
        fun children(): List<Element> = parse(data)
        fun all(id: Long) = children().filter { it.id == id }
    }

    private companion object {
        fun parse(b: ByteArray): List<Element> = buildList {
            var i = 0
            fun number(keepMarker: Boolean): Long {
                val length = Integer.numberOfLeadingZeros(b[i].toInt() and 0xFF) - 23
                var v = (b[i].toLong() and 0xFF).let { if (keepMarker) it else it and ((1L shl (8 - length)) - 1) }
                for (k in 1 until length) v = (v shl 8) or (b[i + k].toLong() and 0xFF)
                i += length
                return v
            }
            while (i < b.size) {
                val at = i
                val id = number(true)
                val size = number(false).toInt()
                add(Element(id, at, b.copyOfRange(i, i + size)))
                i += size
            }
        }
    }

    private fun write(inputs: List<MkvWriter.Input>, subtitles: List<MkvWriter.Subtitle> = emptyList()): Element {
        val out = Files.createTempFile("cs-mkv", ".mkv").toFile().apply { deleteOnExit() }
        MkvWriter.write(out, inputs, subtitles) {}
        return parse(out.readBytes()).single { it.id == 0x18538067L }
    }

    @Test
    fun videoEveryLanguageAndSubtitlesAreInOneFile() {
        val segment = write(
            listOf(
                MkvWriter.Input(clip("h264.ts")),
                MkvWriter.Input(clip("aac.ts"), name = "English", language = "en"),
                MkvWriter.Input(clip("eac3.ts"), name = "[2] Hindi", language = "hin", default = true),
            ),
            listOf(MkvWriter.Subtitle("English", "eng", listOf(SubtitleCue(1000, 2500, "Hello"), SubtitleCue(5000, 9000, "नमस्ते")))),
        )
        val tracks = segment.all(0x1654AE6B).single().children()
        fun text(id: Long) = tracks.map { t -> t.all(id).singleOrNull()?.data?.decodeToString() }
        assertEquals(listOf("V_MPEG4/ISO/AVC", "A_AAC", "A_EAC3", "S_TEXT/UTF8"), text(0x86))
        assertEquals(listOf(null, "English", "[2] Hindi", "English"), text(0x536E))
        assertEquals(listOf<String?>("und", "eng", "hin", "eng"), text(0x22B59C))
        assertEquals(listOf(1L, 0L, 1L, 0L), tracks.map { it.all(0x88).single().number() }, "Hindi plays by itself, subtitles don't")
        val size = tracks[0].all(0xE0).single()
        assertEquals(160L to 90L, size.all(0xB0).single().number() to size.all(0xBA).single().number())

        val clusters = segment.all(0x1F43B675)
        val times = Array(5) { mutableListOf<Long>() }
        for (c in clusters) {
            val start = c.all(0xE7).single().number()
            val blocks = c.all(0xA3) + c.all(0xA0).map { it.all(0xA1).single() }
            blocks.forEach { b -> times[b.data[0].toInt() and 0x7F] += start + ((b.data[1].toInt() shl 8) or (b.data[2].toInt() and 0xFF)) }
        }
        assertEquals(144, times[1].distinct().size, "every picture, each at its own time")
        assertTrue(times[1].max() in 5900..6100, "${times[1].max()}")
        assertTrue(times[2].size in 280..285, "${times[2].size} AAC frames")
        assertEquals(times[2].sorted(), times[2])
        assertTrue(times[3].size in 186..190, "${times[3].size} E-AC-3 frames")
        assertEquals(listOf(1000L, 5000L), times[4])

        // Seeking: each entry points at a cluster starting at that time
        val points = segment.all(0x1C53BB6B).single().children()
        assertEquals(3, points.size)
        for (p in points) {
            val at = p.all(0xB7).single().all(0xF1).single().number().toInt()
            assertEquals(p.all(0xB3).single().number(), clusters.single { it.at == at }.all(0xE7).single().number())
        }
    }

    @Test
    fun fragmentedMp4KeepsItsVideoAndSound() {
        val segment = write(listOf(MkvWriter.Input(clip("frag.mp4"))))
        val tracks = segment.all(0x1654AE6B).single().children()
        assertEquals(listOf("V_MPEG4/ISO/AVC", "A_AAC"), tracks.map { it.all(0x86).single().data.decodeToString() })
        assertEquals(144, segment.all(0x1F43B675).flatMap { it.all(0xA3) }.count { it.data[0] == 0x81.toByte() })
    }

    @Test
    fun aFileItCantReadIsRefused() {
        val junk = Files.createTempFile("cs-junk", ".ts").toFile().apply { writeBytes(ByteArray(188 * 40) { if (it % 188 == 0) 0x47 else 3 }); deleteOnExit() }
        assertFailsWith<Exception> { write(listOf(MkvWriter.Input(junk))) }
    }

    @Test
    fun languagesAreKnownByNameOrCode() {
        assertTrue(DownloadTracks.isLanguage("hindi", "[2] Hindi", null))
        assertTrue(DownloadTracks.isLanguage("hindi", "हिन्दी", "hin"))
        assertTrue(DownloadTracks.isLanguage("hindi", "Audio 2", "hi-IN"))
        assertTrue(DownloadTracks.isLanguage("english", "en", null))
        assertTrue(DownloadTracks.isLanguage("english", "English [CC]", null))
        assertFalse(DownloadTracks.isLanguage("english", "Hindi", "hin"))
        assertEquals("hin", DownloadTracks.codeOf("Hindi [CC]"))
    }

    /** Opt-in: MKV_IN is "video|audio|audio", MKV_OUT the file to write, for checking with other tools. */
    @Test
    fun writesRealFiles() {
        val files = System.getenv("MKV_IN")?.split(';') ?: return
        for ((i, line) in files.withIndex()) {
            val inputs = line.split('|').mapIndexed { n, f -> MkvWriter.Input(File(f), name = "Track $n", language = "hin".takeIf { n == 1 }) }
            val started = System.nanoTime()
            MkvWriter.write(File(System.getenv("MKV_OUT"), "$i.mkv"), inputs, listOf(MkvWriter.Subtitle("English", "eng", listOf(SubtitleCue(1000, 2500, "Hello"))))) {}
            println("REAL $i ${(System.nanoTime() - started) / 1_000_000} ms")
        }
    }
}
