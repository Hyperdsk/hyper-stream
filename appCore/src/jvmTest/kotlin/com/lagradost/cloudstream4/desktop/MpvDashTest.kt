package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.player.MpvPlayer
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * DASH streams with the sound apart, 20 seconds long. FFmpeg's reader of these needed fixes
 * (scripts/player-libs/ffmpeg-dash.patch): these fail with a library built without them.
 */
class MpvDashTest {
    private val requests = AtomicInteger()
    private val stuck = CountDownLatch(1)

    /** What the server does with a file: null sends it, a number is an error, 0 never answers. */
    @Volatile private var answer: (String) -> Int? = { null }
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        executor = threads
        createContext("/") { call ->
            requests.incrementAndGet()
            val path = call.requestURI.path
            val status = answer(path)
            if (status == 0) stuck.await()
            // "long": five hours of the same segment
            val name = path.replace("/long/", "/dash/").let { if (path.startsWith("/long/")) it.replace(Regex("-\\d{5}"), "-00002") else it }
            val all = MpvDashTest::class.java.getResourceAsStream("/player$name")?.use { it.readBytes() }
                ?.let { if (path == "/long/video.mpd") it.decodeToString().replace("PT20.0S", "PT5H").toByteArray() else it }
            val range = call.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.split('-')
            runCatching {
                if (status != null || all == null) return@runCatching call.sendResponseHeaders(status ?: 404, -1)
                val from = range?.get(0)?.toInt() ?: 0
                val to = range?.getOrNull(1)?.toIntOrNull()?.coerceAtMost(all.size - 1) ?: (all.size - 1)
                call.responseHeaders.add("Accept-Ranges", "bytes")
                if (range != null) call.responseHeaders.add("Content-Range", "bytes $from-$to/${all.size}")
                call.sendResponseHeaders(if (range != null) 206 else 200, (to - from + 1).toLong())
                call.responseBody.write(all, from, to - from + 1)
            }
            call.close()
        }
        start()
    }
    private val player = assertNotNull(MpvPlayer.create(), "the player starts").apply { setVolume(0) }

    @AfterTest
    fun close() {
        stuck.countDown()
        player.release()
        server.stop(0)
        threads.shutdownNow()
    }

    private fun open(folder: String, startMs: Long = 0) =
        player.open(StreamSource("http://127.0.0.1:${server.address.port}/$folder/video.mpd", mimeType = StreamSource.DASH), startMs)

    private fun until(what: String, condition: (PlaybackState) -> Boolean): PlaybackState = runBlocking {
        assertNotNull(withTimeoutOrNull(12_000) { player.state.first(condition) }, "$what: ${player.state.value}")
    }

    private fun resumesEndsAndGoesBack(folder: String) {
        open(folder)
        assertTrue(until("starts") { it.started && it.timeMs > 100 }.timeMs < 1_500, "at the start")
        open(folder, startMs = 15_000)
        assertTrue(until("resumes") { it.started && it.timeMs > 15_200 }.timeMs < 17_500)
        until("ends") { it.ended }
        player.seekTo(4_000)
        val before = player.frame
        until("goes on from there") { it.playing && it.timeMs in 4_800..8_000 }
        assertTrue(player.frame !== before, "with pictures")
        player.seekTo(12_000)
        until("jumps ahead") { it.playing && it.timeMs in 12_500..15_000 }
    }

    @Test
    fun segmentsResumeEndAndGoBack() = resumesEndsAndGoesBack("dash")

    @Test
    fun singleFilesResumeEndAndGoBack() = resumesEndsAndGoesBack("dashfile")

    @Test
    fun soundThatStopsWorkingIsNotAskedForForever() {
        answer = { path -> 404.takeIf { Regex("stream1-0000[3-9]").containsMatchIn(path) } }
        open("dash")
        until("plays") { it.timeMs > 1_000 }
        Thread.sleep(3_000)
        val asked = requests.get()
        assertTrue(asked < 150, "$asked requests for 16 files")
        closesAtOnce()
    }

    @Test
    fun closesWhileASegmentHangs() {
        answer = { path -> 0.takeIf { "stream0-00003" in path } }
        open("dash")
        until("plays") { it.timeMs > 500 }
        Thread.sleep(500)
        closesAtOnce()
    }

    @Test
    fun openingPastTheEndStartsOver() {
        open("dash", startMs = 90_000)
        until("plays from the beginning") { it.started && it.playing && it.timeMs in 200..3_000 }
        closesAtOnce()
    }

    /** Closed while it's reading, when FFmpeg's reader used to go round forever. */
    @Test
    fun closesInTheMiddleOfReading() {
        for ((startMs, times) in listOf(0L to 8, 40_000_000L to 3)) repeat(times) { round ->
            val one = assertNotNull(MpvPlayer.create())
            one.setVolume(0)
            one.open(StreamSource("http://127.0.0.1:${server.address.port}/long/video.mpd", mimeType = StreamSource.DASH), startMs)
            val before = requests.get()
            val end = System.currentTimeMillis() + 600
            while (requests.get() < before + 12 && System.currentTimeMillis() < end) Thread.sleep(5)
            Thread.sleep(round * 17L)
            closesAtOnce(one)
        }
    }

    private fun closesAtOnce(player: MpvPlayer = this.player) {
        val t = Thread { player.release() }.apply { isDaemon = true; start() }
        t.join(4_000)
        assertTrue(!t.isAlive, "closing hangs")
    }
}
