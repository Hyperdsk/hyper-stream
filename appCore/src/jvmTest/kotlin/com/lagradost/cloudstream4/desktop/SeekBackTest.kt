package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.player.MpvPlayer
import com.lagradost.cloudstream4.desktop.player.SeekCache
import com.lagradost.cloudstream4.desktop.player.StreamProxy
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Going back in a video plays what was already streamed; the host isn't asked for it again. */
class SeekBackTest {
    private val sent = AtomicLong()
    /** Of that, what it had sent before, in whole pieces of 16 KB. */
    private val again = AtomicLong()
    private val pieces = java.util.BitSet()
    private val refusing = AtomicBoolean()
    private lateinit var server: HttpServer

    @BeforeTest
    fun setUp() {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-seekback").toString())
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            start()
        }
    }

    @AfterTest
    fun tearDown() {
        StreamProxy.clear()
        server.stop(0)
        SettingsStore.update { it.copy(streamConnections = 16) }
    }

    private fun host(path: String) = "http://127.0.0.1:${server.address.port}$path"

    /** Serves [size] bytes from [read], honouring ranges, and counts what it sent. */
    private fun serve(path: String, type: String, size: Long, pace: (Int) -> Unit = {}, read: (Long, ByteArray, Int) -> Unit) {
        server.createContext(path) { ex ->
            if (refusing.get()) { ex.sendResponseHeaders(403, -1); ex.close(); return@createContext }
            val spec = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
            val start = spec?.substringBefore('-')?.toLong() ?: 0L
            val end = spec?.substringAfter('-')?.takeIf { it.isNotEmpty() }?.toLong()?.coerceAtMost(size - 1) ?: (size - 1)
            ex.responseHeaders.set("Content-Type", type)
            ex.responseHeaders.set("Accept-Ranges", "bytes")
            if (spec != null) ex.responseHeaders.set("Content-Range", "bytes $start-$end/$size")
            ex.sendResponseHeaders(if (spec != null) 206 else 200, end - start + 1)
            runCatching {
                val buffer = ByteArray(16 * 1024)
                var at = start
                ex.responseBody.use { out ->
                    while (at <= end) {
                        val n = minOf(buffer.size.toLong(), end - at + 1).toInt()
                        pace(n)
                        read(at, buffer, n)
                        out.write(buffer, 0, n)
                        sent.addAndGet(n.toLong())
                        val piece = (at / buffer.size).toInt()
                        if (synchronized(pieces) { pieces[piece].also { pieces.set(piece) } }) again.addAndGet(n.toLong())
                        at += n
                    }
                }
            }
            ex.close()
        }
    }

    /** What the player does: asks from [start] to the end and hangs up after [count] bytes. */
    private fun read(url: String, start: Long, count: Int): ByteArray {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        c.setRequestProperty("Range", "bytes=$start-")
        c.readTimeout = 20_000
        assertEquals(206, c.responseCode)
        assertTrue(c.getHeaderField("Content-Range").startsWith("bytes $start-"))
        return c.inputStream.use { it.readNBytes(count) }.also { c.disconnect() }
    }

    private val pattern = Random(3).nextBytes(1 shl 20)
    private fun expected(start: Long, count: Int) = ByteArray(count) { pattern[((start + it) % 1_048_573).toInt()] }
    private fun film(size: Long) = serve("/film.mkv", "video/x-matroska", size) { at, buffer, n ->
        for (i in 0 until n) buffer[i] = pattern[((at + i) % 1_048_573).toInt()]
    }

    private fun goingBackIsFree(connections: Int, watched: Int) {
        SettingsStore.update { it.copy(streamConnections = connections) }
        val size = 400L shl 20
        film(size)
        val url = StreamProxy.proxiedUrl(host("/film.mkv"), null, emptyMap(), parallel = true)
        assertContentEquals(expected(0, watched), read(url, 0, watched))
        Thread.sleep(700) // what was on its way when the player hung up
        val before = sent.get()
        // Back to near the start, off any block's edge, and nothing the host could refuse matters
        refusing.set(true)
        val from = 3_000_001L
        val count = watched - from.toInt() - (2 shl 20)
        assertContentEquals(expected(from, count), read(url, from, count))
        assertEquals(before, sent.get(), "nothing was downloaded again")
        // Past what was streamed: from the host again, joined without a seam
        refusing.set(false)
        val edge = watched - (3L shl 20)
        assertContentEquals(expected(edge, 40 shl 20), read(url, edge, 40 shl 20))
    }

    @Test
    fun goingBackWithOneConnection() = goingBackIsFree(connections = 1, watched = 150 shl 20)

    @Test
    fun goingBackFurtherThanMemoryHolds() = goingBackIsFree(connections = 16, watched = 200 shl 20)

    @Test
    fun jumpingAwayAndBackQuicklyKeepsPlaying() {
        SettingsStore.update { it.copy(streamConnections = 8) }
        val size = 400L shl 20
        // Slow enough that the pieces are still on their way when the player jumps
        serve("/film.mkv", "video/x-matroska", size, pace = { Thread.sleep(2) }) { at, buffer, n ->
            for (i in 0 until n) buffer[i] = pattern[((at + i) % 1_048_573).toInt()]
        }
        val url = StreamProxy.proxiedUrl(host("/film.mkv"), null, emptyMap(), parallel = true)
        val places = listOf(10L shl 20, 200L shl 20)
        repeat(30) { i ->
            val from = places[i % 2] + i * 40_000
            assertContentEquals(expected(from, 300_000), read(url, from, 300_000), "jump $i")
        }
    }

    @Test
    fun theCacheKeepsTheNewestAndJoinsPieces() {
        val block = SeekCache.BLOCK
        val cache = SeekCache.create(4L * block)!!
        cache.use {
            val bytes = expected(0, 6 * block)
            // In odd pieces, across blocks' edges
            var at = 0
            while (at < 3 * block) { val n = minOf(70_001, 3 * block - at); cache.write("a", at.toLong(), bytes, at, n); at += n }
            assertContentEquals(bytes.copyOfRange(5, 3 * block), cache.readFully("a", 5, 3L * block))
            assertTrue(!cache.holds("a", 0, 3L * block + 1) && !cache.holds("b", 0, 1))
            // Two more than fit: the ones used longest ago go
            cache.write("b", 0, bytes, 0, 2 * block)
            assertTrue(cache.holds("b", 0, 2L * block) && cache.holds("a", 2L * block, 3L * block))
            assertTrue(!cache.holds("a", 0, 1))
            cache.forget { it == "b" }
            assertTrue(!cache.holds("b", 0, 1))
            // A stretch apart from what a block holds replaces it, never fills the hole with rubbish
            cache.write("c", 10, bytes, 10, 100)
            cache.write("c", 500, bytes, 500, 100)
            assertTrue(!cache.holds("c", 10, 600) && !cache.holds("c", 110, 111))
            assertContentEquals(bytes.copyOfRange(500, 600), cache.readFully("c", 500, 600))
        }
        // Closed: nothing there, and nothing breaks
        cache.write("a", 0, ByteArray(10), 0, 10)
        assertEquals(0, cache.read("a", 0, ByteArray(10)))
    }

    private fun hls(connections: Int, count: Int) {
        SettingsStore.update { it.copy(streamConnections = connections) }
        val size = 300_000
        serve("/hls/seg", "video/mp2t", size.toLong()) { at, buffer, n -> for (i in 0 until n) buffer[i] = pattern[(at + i).toInt()] }
        server.createContext("/hls/index.m3u8") { ex ->
            val body = buildString {
                appendLine("#EXTM3U"); appendLine("#EXT-X-TARGETDURATION:4")
                repeat(count) { appendLine("#EXTINF:4.0,"); appendLine("seg$it.ts") }
                appendLine("#EXT-X-ENDLIST")
            }.toByteArray()
            ex.responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl")
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        val playlist = URI(StreamProxy.proxiedUrl(host("/hls/index.m3u8"), null, emptyMap())).toURL().readText()
        val urls = playlist.lines().filter { it.startsWith("http") }
        assertEquals(count, urls.size)
        fun get(i: Int) = URI(urls[i]).toURL().openStream().use { it.readBytes() }
        urls.indices.forEach { assertEquals(size, get(it).size) }
        Thread.sleep(500)
        val before = sent.get()
        refusing.set(true)
        listOf(0, 1, 2, 30).forEach { assertContentEquals(pattern.copyOf(size), get(it), "segment $it") }
        assertEquals(before, sent.get(), "no segment was downloaded again")
    }

    @Test
    fun goingBackInAPlaylistWithOneConnection() = hls(connections = 1, count = 40)

    @Test
    fun goingBackInALongPlaylist() = hls(connections = 16, count = 200)

    /**
     * The real player, a host with a slow start and 3 MB/s. Opt in: CLOUDSTREAM_SEEK_TEST=/path/to/film.mkv,
     * CLOUDSTREAM_SEEK_CONNECTIONS=1.
     */
    @Test
    fun thePlayerGoesBackWithoutDownloading() {
        val film = System.getenv("CLOUDSTREAM_SEEK_TEST")?.let(::File)
        org.junit.Assume.assumeTrue("set CLOUDSTREAM_SEEK_TEST to a video file", film != null)
        film!!
        SettingsStore.update { it.copy(streamConnections = System.getenv("CLOUDSTREAM_SEEK_CONNECTIONS")?.toInt() ?: 1) }
        val lock = Any()
        var free = System.nanoTime()
        fun pace(n: Int) {
            val wait = synchronized(lock) {
                val now = System.nanoTime()
                free = maxOf(free, now) + n * 1_000_000_000L / (3L shl 20)
                (free - now) / 1_000_000
            }
            if (wait > 0) Thread.sleep(wait)
        }
        val first = ThreadLocal.withInitial { 0L }
        serve("/film.${film.extension}", "video/x-matroska", film.length(), ::pace) { at, buffer, n ->
            if (first.get() == 0L) { first.set(1L); Thread.sleep(1_000) }
            RandomAccessFile(film, "r").use { it.seek(at); it.readFully(buffer, 0, n) }
        }
        val player = checkNotNull(MpvPlayer.create())
        val report = StringBuilder()
        try {
            fun until(what: String, seconds: Int, done: () -> Boolean): Long {
                val started = System.nanoTime()
                while (!done()) {
                    if ((System.nanoTime() - started) / 1e9 > seconds) error("$what took over $seconds s, at ${player.state.value.timeMs} ms\n$report")
                    Thread.sleep(20)
                }
                return (System.nanoTime() - started) / 1_000_000
            }
            player.open(StreamSource(StreamProxy.proxiedUrl(host("/film.${film.extension}"), null, emptyMap(), parallel = true)))
            report.append("started after ${until("starting", 30) { player.state.value.timeMs > 500 }} ms; ")
            until("playing", 40) { player.state.value.timeMs > 25_000 }
            for (target in listOf(5_000L, 15_000L)) {
                val before = sent.get()
                val beforeAgain = again.get()
                player.seekTo(target)
                val took = until("going back to $target", 30) { player.state.value.timeMs.let { it > target + 300 && it < target + 5_000 } }
                Thread.sleep(3_000)
                report.append("back to ${target / 1000} s: $took ms, ${(sent.get() - before) / 1024} KB downloaded in it and 3 s after, ${(again.get() - beforeAgain) / 1024} KB of it again; ")
                assertTrue(again.get() - beforeAgain < 1 shl 20, "what was streamed isn't downloaded again: $report")
            }
        } finally {
            println("PLAYS $report")
            Thread { player.release() }.apply { isDaemon = true; start() }.join(10_000)
        }
    }
}
