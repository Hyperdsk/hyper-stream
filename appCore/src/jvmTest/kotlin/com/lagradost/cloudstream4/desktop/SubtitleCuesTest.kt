package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.player.SubtitleCues
import com.lagradost.cloudstream4.desktop.ui.styled
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubtitleCuesTest {
    private fun parse(text: String) = assertNotNull(SubtitleCues.parse(text))
    private fun SubtitleCues.textAt(ms: Long) = at(ms).map { it.text }

    @Test
    fun readsSrt() {
        val subs = parse("\uFEFF1\r\n00:00:01,000 --> 00:00:03,500\r\n<i>Hello</i>\r\nthere\r\n\r\n2\r\n00:00:04,000 --> 00:00:05,000\r\n<font color=\"#fff\">Bye</font> &amp; {\\an8}thanks\r\n")
        assertEquals(emptyList(), subs.textAt(999))
        assertEquals(listOf("<i>Hello</i>\nthere"), subs.textAt(1_000))
        assertEquals(emptyList(), subs.textAt(3_500))
        assertEquals(listOf("Bye &amp; thanks"), subs.textAt(4_500))
        assertTrue(subs.at(4_500).single().top)
        assertEquals("Bye & thanks", styled(subs.textAt(4_500).single()).text)
    }

    @Test
    fun readsVttWithShortTimesNotesAndPositions() {
        val subs = parse("WEBVTT\nKind: captions\n\nNOTE made by hand\n\nSTYLE\n::cue { color: red }\n\nintro\n00:01.000 --> 00:02.000 line:10% align:center\n<v Ravi><c.yellow>Up here</c>\n\n01:00:00.500 --> 01:00:01.000 line:90%\nLate\n")
        assertEquals(listOf("Up here"), subs.textAt(1_500))
        assertTrue(subs.at(1_500).single().top)
        assertEquals(listOf("Late"), subs.textAt(3_600_700))
        assertTrue(!subs.at(3_600_700).single().top)
    }

    @Test
    fun overlappingLinesShowTogetherAndALongOneIsNotForgotten() {
        val subs = parse("1\n00:00:01,000 --> 00:01:00,000\nSign on the wall\n\n" + (2..40).joinToString("\n\n") { "$it\n00:00:%02d,000 --> 00:00:%02d,900\nLine $it".format(it, it) })
        assertEquals(listOf("Sign on the wall", "Line 39"), subs.textAt(39_500))
        assertEquals(listOf("Sign on the wall"), subs.textAt(50_000))
    }

    @Test
    fun linesWithoutABlankLineBetweenThemAreSeparate() {
        val subs = parse("1\n00:00:01,000 --> 00:00:02,000\nOne\n2\n00:00:02,000 --> 00:00:03,000\nTwo\n")
        assertEquals(listOf("One"), subs.textAt(1_500))
        assertEquals(listOf("Two"), subs.textAt(2_500))
    }

    @Test
    fun oldEncodingsAreReadByLanguage() {
        val file = File.createTempFile("subs", ".srt").apply { deleteOnExit() }
        val line = "1\n00:00:01,000 --> 00:00:02,000\nسلام\n"
        file.writeBytes(line.toByteArray(charset("windows-1256")))
        assertEquals(listOf("سلام"), SubtitleCues.read(file, "Urdu")!!.textAt(1_500))
        file.writeText(line)
        assertEquals(listOf("سلام"), SubtitleCues.read(file)!!.textAt(1_500))
    }

    @Test
    fun aFileWithoutSubtitlesOrWithItsOwnLayoutIsLeftToThePlayer() {
        assertNull(SubtitleCues.parse("<html>Not found</html>"))
        val ass = File.createTempFile("subs", ".ass").apply { deleteOnExit(); writeText("[Script Info]") }
        assertNull(SubtitleCues.read(ass))
    }
}
