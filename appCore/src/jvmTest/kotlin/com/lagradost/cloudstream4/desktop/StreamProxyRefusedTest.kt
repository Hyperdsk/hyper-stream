package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.player.StreamProxy
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A host that refuses the video playlist (403), with 99999 s placeholder subtitle tracks: the player
 * opens each subtitle first, and retrying the refused video playlist for each one held them up
 * so long that the player gave up before asking for the video. Now they answer at once and the
 * refusing host is reported.
 */
class StreamProxyRefusedTest {
    private fun send(ex: HttpExchange, body: String) {
        ex.responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl")
        val bytes = body.toByteArray()
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    @Test
    fun refusedVideoPlaylistDoesNotHoldUpSubtitles() {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-refused").toString())
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            executor = Executors.newCachedThreadPool()
            createContext("/master.m3u8") { ex ->
                send(
                    ex,
                    "#EXTM3U\n" +
                        (1..4).joinToString("") { "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"S$it\",URI=\"subs/$it.m3u8\"\n" } +
                        "#EXT-X-STREAM-INF:BANDWIDTH=1000000,SUBTITLES=\"subs\"\nvideo/1080p.m3u8\n",
                )
            }
            createContext("/subs/") { ex -> send(ex, "#EXTM3U\n#EXT-X-TARGETDURATION:99999\n#EXTINF:99999.0,\nsub.vtt\n#EXT-X-ENDLIST\n") }
            createContext("/video/") { ex -> ex.sendResponseHeaders(403, -1); ex.close() }
            start()
        }
        val base = "http://127.0.0.1:${server.address.port}"
        try {
            val refusedSource = StreamProxy.proxiedUrl("$base/master.m3u8", null, emptyMap())
            val master = get(refusedSource).second
            val subtitles = Regex("URI=\"([^\"]+)\"").findAll(master).map { it.groupValues[1] }.toList()
            assertEquals(4, subtitles.size, master)
            val started = System.nanoTime()
            subtitles.forEach { assertEquals(200, get(it).first) }
            val ms = (System.nanoTime() - started) / 1_000_000
            assertTrue(ms < 3_000, "4 subtitle playlists took $ms ms")
            val refusedBy = runBlocking { withTimeout(5_000) { StreamProxy.stats.first { it.refusedBy != null }.refusedBy } }
            assertEquals("127.0.0.1", refusedBy)

            // Another source takes over, as in PlayerModel.playLink: it wasn't refused, so nothing says so
            StreamProxy.proxiedUrl("$base/other.m3u8", null, emptyMap())
            StreamProxy.release(refusedSource)
            assertNull(StreamProxy.stats.value.refusedBy)
            Thread.sleep(1_200) // past the next updates of the stats
            assertNull(StreamProxy.stats.value.refusedBy)
        } finally {
            StreamProxy.clear()
            server.stop(0)
        }
    }

    private fun get(url: String): Pair<Int, String> {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        return c.responseCode to (if (c.responseCode < 400) c.inputStream.use { String(it.readBytes()) } else "")
    }
}
