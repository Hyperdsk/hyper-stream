package com.lagradost.cloudstream4.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.player.MpvPlayer
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.player.SeekPreview
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The desktop player on a 20 second clip with two sound tracks and two subtitle tracks. */
class MpvPlayerTest {
    private val clip = TestClip.copy()
    private val source = StreamSource(clip.toPath().toUri().toString())

    // Not skipped when it's missing: the player comes with the app, so it has to be there
    private val player = assertNotNull(MpvPlayer.create(), "the player starts").apply { setVolume(0) }

    @AfterTest
    fun close() {
        player.release()
        clip.parentFile.deleteRecursively()
    }

    private fun until(what: String, seconds: Int = 15, condition: (PlaybackState) -> Boolean): PlaybackState = runBlocking {
        assertNotNull(withTimeoutOrNull(seconds * 1000L) { player.state.first(condition) }, "$what: ${player.state.value}")
    }

    private fun untilTrue(what: String, seconds: Int = 10, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!condition()) { assertTrue(System.currentTimeMillis() < end, "$what: ${player.state.value}"); Thread.sleep(20) }
    }

    /** The share of white in the bottom part of the picture: subtitles are white, the clip isn't. */
    private fun white(picture: ImageBitmap?): Double {
        val pixels = (picture ?: return 0.0).toPixelMap()
        var white = 0; var all = 0
        for (y in pixels.height * 3 / 4 until pixels.height) for (x in 0 until pixels.width step 2) {
            val c = pixels[x, y]; all++; if (c.red > 0.9f && c.green > 0.9f && c.blue > 0.9f) white++
        }
        return white.toDouble() / all
    }

    @Test
    fun playsAndShowsPictures() {
        assertFalse(player.state.value.playing)
        player.open(source)
        assertTrue(player.state.value.buffering, "loading until the first picture")
        val s = until("plays") { it.timeMs > 1_000 }
        assertTrue(s.playing && s.started && !s.buffering && !s.ended)
        assertTrue(s.lengthMs in 19_900..20_100, "the length: ${s.lengthMs}")
        val picture = assertNotNull(player.captureFrame())
        assertEquals(640 to 360, picture.width to picture.height, "the video's own size, no padding")
        // The clip's background is 204060
        val c = picture.toPixelMap()[10, 180]
        assertTrue(c.red in 0.05f..0.2f && c.green in 0.2f..0.3f && c.blue in 0.32f..0.45f, "the right colors: $c")
    }

    @Test
    fun readsTheFilesChapters() {
        val file = java.io.File(clip.parentFile, "chapters.mkv")
        javaClass.getResourceAsStream("/player/chapters.mkv")!!.use { file.writeBytes(it.readBytes()) }
        player.open(StreamSource(file.toPath().toUri().toString()))
        val chapters = until("the chapters") { it.chapters.isNotEmpty() }.chapters
        assertEquals(listOf(0L to "Opening", 1_000L to "Chapter 2", 2_000L to "The end"), chapters.map { it.startMs to it.title })
        player.open(source)
        until("the next video, which has none") { it.started && it.chapters.isEmpty() }
    }

    @Test
    fun startsWhereItWasLeftAndSeeks() {
        player.open(source, startMs = 9_000)
        assertEquals(9_000, player.state.value.timeMs, "shows where it will start while it loads")
        val s = until("resumes") { it.started && it.timeMs > 9_100 }
        assertTrue(s.timeMs < 11_000, "starts there, not later: ${s.timeMs}")
        player.seekTo(15_000)
        assertEquals(15_000, player.state.value.timeMs, "shows the target at once")
        assertTrue(until("jumps ahead") { it.timeMs > 15_100 }.timeMs < 17_000)
        player.seekBy(-12_000)
        assertTrue(until("jumps back") { it.timeMs in 3_000..6_000 && !it.buffering }.playing)
        // The next video starts at its own beginning, not where the last one did
        player.open(source)
        assertTrue(until("starts over") { it.started && it.timeMs > 100 }.timeMs < 2_000)
    }

    @Test
    fun pausesEndsAndPlaysAgain() {
        player.open(source, startMs = 17_000)
        until("plays") { it.started }
        player.togglePause()
        until("pauses") { !it.playing }
        val at = player.state.value.timeMs
        Thread.sleep(400)
        assertTrue(player.state.value.timeMs - at < 100, "stands still while paused")
        player.togglePause()
        until("goes on") { it.playing }
        val end = until("ends") { it.ended }
        assertTrue(!end.playing && end.error == null)
        assertNotNull(player.frame, "the last picture stays")
        player.seekTo(5_000)
        until("going back from the end plays") { it.playing && !it.ended && it.timeMs in 5_100..8_000 }
        player.seekTo(19_500)
        until("ends again") { it.ended }
        player.togglePause()
        until("play at the end starts over") { it.playing && !it.ended && it.timeMs in 100..3_000 }
    }

    @Test
    fun tracksAndSubtitles() {
        player.open(source)
        val s = until("lists the tracks") { it.started && it.audioTracks.size == 2 && it.subtitleTracks.size == 2 }
        assertEquals(listOf("English", "Dubbed - [Hindi]"), s.audioTracks.map { it.name })
        assertEquals(listOf("English", "Urdu"), s.subtitleTracks.map { it.name })
        assertEquals(-1, s.subtitleTrack, "no subtitles unless picked")
        assertEquals(s.audioTracks[0].id, s.audioTrack)
        player.setAudioTrack(s.audioTracks[1].id)
        until("the other sound") { it.audioTrack == s.audioTracks[1].id }

        val without = white(player.captureFrame())
        player.setSubtitleTrack(s.subtitleTracks[0].id)
        until("subtitles on") { it.subtitleTrack == s.subtitleTracks[0].id }
        untilTrue("drawn in the picture") { white(player.captureFrame()) > without + 0.001 }
        player.setSubtitleTrack(-1)
        until("subtitles off") { it.subtitleTrack == -1 }
        untilTrue("gone from the picture") { white(player.captureFrame()) < without + 0.0002 }

        val file = File(clip.parentFile, "mine.srt").apply { writeText("1\n00:00:00,000 --> 00:00:20,000\nWWWWWWWW\n") }
        player.addSubtitle(file.toPath().toUri().toString())
        until("an added file is listed and shown") { it.subtitleTracks.size == 3 && it.subtitleTrack == it.subtitleTracks[2].id }
        untilTrue("and drawn") { white(player.captureFrame()) > without + 0.001 }
        // The look changes while it plays
        SettingsStore.update { it.copy(subtitleColor = "yellow") }
        untilTrue("no longer white") { white(player.captureFrame()) < without + 0.0002 }
        SettingsStore.update { it.copy(subtitleColor = "white") }
    }

    @Test
    fun soundSpeedAndSeparateSound() {
        // Characters that mean something to mpv; Windows allows no colon in a name
        val name = if (System.getProperty("os.name").startsWith("Win")) "it's, a; sound.mkv" else "it's, a:; sound.mkv"
        val sound = File(clip.parentFile, name).apply { writeBytes(clip.readBytes()) }
        player.open(source.copy(audio = StreamSource(sound.toPath().toUri().toString())))
        until("the separate sound is there") { it.started && it.audioTracks.size == 4 }
        player.setClearDialogue(true)
        player.setRate(2f)
        val from = player.state.value.timeMs
        val t0 = System.nanoTime()
        until("moves on") { it.timeMs > from + 4_000 }
        val took = (System.nanoTime() - t0) / 1_000_000
        assertTrue(took in 1_500..2_700, "twice as fast: 4 s in $took ms")
        player.setClearDialogue(false)
        player.setVolume(150)
        player.toggleMute()
        assertTrue(player.state.value.muted)
        player.setVolume(0)
        assertFalse(player.state.value.muted, "changing the volume unmutes")
        player.open(source)
        assertEquals(2f, player.state.value.rate, "the speed carries over")
    }

    @Test
    fun aBrokenLinkSaysSoAndTheNextOnePlays() {
        player.open(StreamSource(File(clip.parentFile, "missing.mkv").toPath().toUri().toString()))
        assertFalse(until("an error") { it.error != null }.buffering)
        player.open(source)
        assertEquals(null, player.state.value.error)
        until("plays after it") { it.timeMs > 300 }
        // Several in a row: only the last one counts
        repeat(4) { player.open(StreamSource(File(clip.parentFile, "missing$it.mkv").toPath().toUri().toString())) }
        player.open(source, startMs = 6_000)
        val s = until("the last one plays") { it.started && it.timeMs > 6_200 }
        assertEquals(null, s.error)
        player.stop()
        assertEquals(null, player.frame)
        Thread.sleep(300)
        assertEquals(null, player.frame, "nothing is drawn after stopping")
        assertFalse(player.state.value.playing)
    }

    /**
     * The app goes on to the next episode when a video ends, so a host that gives up mustn't look
     * like that. In a video of some MB (CLOUDSTREAM_PLAYER_TEST) mpv's clock jumps to the end then.
     */
    @Test
    fun aHostThatStopsHalfwayIsNotTheEnd() {
        val bytes = (System.getenv("CLOUDSTREAM_PLAYER_TEST")?.let(::File) ?: clip).readBytes()
        // The start and the index at the end, not what's between
        val served = bytes.size * 4 / 10
        val index = bytes.size * 90 / 100
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/video.mkv") { ex ->
                val start = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
                if (start in served until index) {
                    ex.sendResponseHeaders(403, -1)
                } else runCatching {
                    ex.responseHeaders.set("Accept-Ranges", "bytes")
                    ex.responseHeaders.set("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
                    ex.sendResponseHeaders(206, (bytes.size - start).toLong())
                    ex.responseBody.write(bytes, start, (if (start < served) served else bytes.size) - start)
                    ex.responseBody.flush()
                }
                ex.close()
            }
            executor = Executors.newCachedThreadPool()
            start()
        }
        try {
            val url = StreamSource("http://127.0.0.1:${server.address.port}/video.mkv")
            player.setRate(4f)
            player.open(url)
            until("stops where the host did", 40) { it.ended || it.error != null }
            Thread.sleep(500)
            val length = player.state.value.lengthMs
            assertTrue(player.state.value.timeMs in length / 5..length * 6 / 10, "at the place it got to: ${player.state.value.timeMs} of $length")
            // Resuming in the part it refuses
            val start = length * 6 / 10
            player.open(url, startMs = start)
            until("gives up", 40) { it.ended || it.error != null }
            Thread.sleep(500)
            assertTrue(player.state.value.timeMs <= start + 500, "still where it should have started: ${player.state.value.timeMs} of $length")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun closesWhileLoading() {
        val server = java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())
        try {
            // A host that takes the request and never answers
            val stuck = assertNotNull(MpvPlayer.create())
            stuck.open(StreamSource("http://127.0.0.1:${server.localPort}/video.mkv"))
            Thread.sleep(300)
            val t0 = System.nanoTime()
            stuck.release()
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 3_000, "closing took ${(System.nanoTime() - t0) / 1_000_000} ms")
        } finally {
            server.close()
        }
    }

    @Test
    fun seekPreviewsShowThatMoment() {
        val preview = assertNotNull(player.createPreview())
        try {
            preview.open(source.url)
            // The red square moves with time: at 30 pixels a second, half the size here
            fun square(p: ImageBitmap): Int = p.toPixelMap().let { m -> (0 until m.width).firstOrNull { m[it, 20].red > 0.7f } ?: -1 }
            for (at in listOf(2_000L, 12_000L)) {
                preview.request(at)
                untilTrue("a picture for $at") { preview.thumbnail != null }
                Thread.sleep(400)
                val picture = assertNotNull(preview.thumbnail)
                assertEquals(SeekPreview.WIDTH, picture.width)
                assertEquals(180, picture.height)
                // Its nearest full picture is at most 2 s away from the middle of those 5 seconds
                val seconds = square(picture) / 15.0
                val middle = at / SeekPreview.BUCKET_MS * 5 + 2.5
                assertTrue(seconds in middle - 2.2..middle + 2.2, "the picture is from $seconds s, wanted about $middle")
            }
        } finally {
            preview.release()
        }
    }
}
