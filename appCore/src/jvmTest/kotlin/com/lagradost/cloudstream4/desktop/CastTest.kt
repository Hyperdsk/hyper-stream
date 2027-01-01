package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.cast.CastDevice
import com.lagradost.cloudstream4.desktop.cast.CastDevices
import com.lagradost.cloudstream4.desktop.cast.CastEngine
import com.lagradost.cloudstream4.desktop.cast.CastRelay
import com.lagradost.cloudstream4.desktop.cast.ChromecastTarget
import com.lagradost.cloudstream4.desktop.cast.DlnaTarget
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.SubtitleCue
import com.lagradost.cloudstream4.desktop.player.SubtitleCues
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Casting, to stand-ins for a Chromecast and a smart TV that speak as the real ones do. */
class CastTest {
    private val here = InetAddress.getByName("127.0.0.1")

    // ---------- The relay ----------

    private class Answer(val code: Int, val headers: Map<String, String>, val body: ByteArray) { val text get() = String(body) }
    private fun get(url: String, vararg headers: Pair<String, String>, method: String = "GET"): Answer = (URI(url).toURL().openConnection() as HttpURLConnection).run {
        requestMethod = method
        headers.forEach { (k, v) -> setRequestProperty(k, v) }
        val body = runCatching { (if (responseCode < 400) inputStream else errorStream)?.readBytes() }.getOrNull() ?: ByteArray(0)
        Answer(responseCode, headerFields.filterKeys { it != null }.map { it.key.lowercase() to it.value.first() }.toMap(), body)
    }

    private fun site(work: (HttpServer) -> Unit): HttpServer = HttpServer.create(InetSocketAddress(here, 0), 0).apply { work(this); executor = java.util.concurrent.Executors.newCachedThreadPool(); start() }

    @Test
    fun theRelaySendsHeadersAndLeadsPlaylistsThroughItself() {
        val asked = CopyOnWriteArrayList<String>()
        val site = site { s ->
            s.createContext("/") { ex ->
                asked += "${ex.requestURI} ${ex.requestHeaders.getFirst("Referer")} ${ex.requestHeaders.getFirst("Range")}"
                val (type, body) = when (ex.requestURI.path) {
                    "/v/master" -> "text/plain" to "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"audio/hi.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\n720/list?t=1\n"
                    "/v/720/list" -> "application/vnd.apple.mpegurl" to "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"/k.key\"\n#EXTINF:4,\nseg1.jpg\n#EXTINF:4,\nhttp://127.0.0.1:${s.address.port}/other/seg2.ts\n#EXT-X-ENDLIST\n"
                    "/v/720/seg1.jpg" -> "image/jpeg" to "segment"
                    else -> "video/mp4" to "0123456789"
                }
                val range = ex.requestHeaders.getFirst("Range")?.let { Regex("bytes=(\\d+)-(\\d+)").find(it)!!.destructured.let { (a, b) -> a.toInt()..b.toInt() } }
                val bytes = body.toByteArray().let { if (range != null) it.sliceArray(range) else it }
                ex.responseHeaders.set("Content-Type", type)
                if (range != null) ex.responseHeaders.set("Content-Range", "bytes ${range.first}-${range.last}/10")
                ex.sendResponseHeaders(if (range != null) 206 else 200, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
            }
        }
        val base = "http://127.0.0.1:${site.address.port}"
        CastRelay(here).use { relay ->
            val video = relay.share(StreamSource("$base/film", mapOf("Referer" to "https://site.invalid/")))
            assertFalse(base in video, "the TV never sees where it's from")
            val part = get(video, "Range" to "bytes=2-4")
            assertEquals(Triple(206, "234", "bytes 2-4/10"), Triple(part.code, part.text, part.headers["content-range"]))
            assertEquals("/film https://site.invalid/ bytes=2-4", asked.last())
            assertEquals("*", part.headers["access-control-allow-origin"])

            val master = get(relay.share(StreamSource("$base/v/master", mapOf("Referer" to "r"), StreamSource.HLS)))
            assertEquals(StreamSource.HLS, master.headers["content-type"])
            assertFalse("audio/hi.m3u8" in master.text || "720/list" in master.text, master.text)
            val list = get(master.text.lines().last { it.startsWith("http") })
            val segments = list.text.lines().filter { it.startsWith("http") }
            assertEquals(2, segments.size)
            // A segment disguised as a picture
            assertEquals("segment" to "video/mp2t", get(segments[0]).let { it.text to it.headers["content-type"] })
            assertEquals("/v/720/seg1.jpg r null", asked.last())
            get(Regex("URI=\"([^\"]+)\"").find(list.text)!!.groupValues[1])
            assertEquals("/k.key r null", asked.last())
            // Asked again, the same address: a live playlist would fill the memory otherwise
            assertEquals(list.text, get(master.text.lines().last { it.startsWith("http") }).text)

            // Nothing that wasn't shared
            val root = video.substringBeforeLast('/').substringBeforeLast('/')
            listOf("$root/", "$root/1.mp4", "${video}x", "$root/../../etc/passwd").forEach { assertEquals(404, get(it).code, it) }
            assertEquals(405, get(video, method = "DELETE").code)
        }
        site.stop(0)
    }

    @Test
    fun downloadsAreServedFromTheirFile() {
        val file = Files.createTempFile("cast é", ".mkv").toFile().apply { writeText("0123456789") }
        CastRelay(here).use { relay ->
            val url = relay.share(StreamSource(file.toPath().toUri().toString()))
            assertTrue(url.endsWith(".mkv"))
            get(url).let { assertEquals(Triple("0123456789", "10", "video/x-matroska"), Triple(it.text, it.headers["content-length"], it.headers["content-type"])) }
            assertEquals("789", get(url, "Range" to "bytes=7-").text)
            assertEquals("89", get(url, "Range" to "bytes=-2").text)
            assertEquals(416, get(url, "Range" to "bytes=50-").code)
        }
        file.delete()
    }

    // ---------- Finding them ----------

    @Test
    fun aChromecastsAnswerIsRead() {
        fun name(vararg parts: String) = ByteArrayOutputStream().apply { parts.forEach { write(it.toByteArray().size); write(it.toByteArray()) } }.toByteArray()
        fun u16(n: Int) = byteArrayOf((n shr 8).toByte(), n.toByte())
        val service = name("_googlecast", "_tcp", "local") + 0
        // The instance's name points back at the service's, at 12
        val instance = name("Chromecast-abc") + byteArrayOf(0xc0.toByte(), 12)
        val text = name("id=abc", "fn=Wohnzimmer é", "md=Chromecast")
        val target = name("abc", "local") + 0
        fun record(owner: ByteArray, type: Int, data: ByteArray) = owner + u16(type) + u16(1) + byteArrayOf(0, 0, 0, 120) + u16(data.size) + data
        val packet = byteArrayOf(0, 0, 0x84.toByte(), 0) + u16(0) + u16(1) + u16(0) + u16(2) +
            record(service, 12, instance) + record(instance, 33, u16(0) + u16(0) + u16(8009) + target) + record(instance, 16, text)
        val found = assertNotNull(CastDevices.chromecast(packet, here))
        assertEquals("Wohnzimmer é" to 8009, found.name to found.port)
        assertNull(CastDevices.chromecast(packet.copyOf(40), here))
        // One that points at itself
        assertNull(CastDevices.chromecast(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0xc0.toByte(), 12, 0, 12), here))
    }

    @Test
    fun aSmartTvsDescriptionIsRead() {
        val description = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><friendlyName>Tom &amp; Ann's TV</friendlyName><serviceList>
            <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/rc</controlURL></service>
            <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>av/control</controlURL></service></serviceList></device></root>"""
        val tv = assertNotNull(CastDevices.dlna(description, "http://127.0.0.1:99/desc/tv.xml", here))
        assertEquals(CastDevice.Dlna("Tom & Ann's TV", here, "http://127.0.0.1:99/desc/av/control", "http://127.0.0.1:99/rc"), tv)
        assertNull(CastDevices.dlna(description.replace("av/control", "http://elsewhere.invalid/x"), "http://127.0.0.1:99/tv.xml", here), "commands only go to the TV itself")
        assertEquals("http://1.2.3.4/x", CastDevices.location("HTTP/1.1 200 OK\r\nLOCATION: http://1.2.3.4/x\r\n\r\n"))
    }

    @Test
    fun subtitlesBecomeAFileATvReads() {
        val vtt = CastEngine.webVtt(SubtitleCues(listOf(SubtitleCue(1_000, 2_500, "<i>Hello</i>\n\nthere"), SubtitleCue(3_600_000, 3_601_000, "Up", top = true))), 500)
        assertEquals("WEBVTT\n\n00:00:01.500 --> 00:00:03.000\n<i>Hello</i>\nthere\n\n01:00:00.500 --> 01:00:01.500 line:5%\nUp\n", vtt)
    }

    // ---------- Stand-ins ----------

    /** Plays by the clock, and says so as a Chromecast's own player does. */
    private inner class FakeChromecast : AutoCloseable {
        val got = CopyOnWriteArrayList<String>()
        val loads = CopyOnWriteArrayList<com.fasterxml.jackson.databind.JsonNode>()
        @Volatile var refuse = false
        /** Connects, but never starts its player. */
        @Volatile var asleep = false
        private val folder = Files.createTempDirectory("cast-key").toFile()
        private val server = run {
            val store = File(folder, "k.p12")
            ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "a", "-keyalg", "RSA", "-storetype", "PKCS12", "-keystore", store.path, "-storepass", "changeit", "-dname", "CN=cast").start().waitFor()
            val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, "changeit".toCharArray()) } }
            SSLContext.getInstance("TLS").apply { init(KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, "changeit".toCharArray()) }.keyManagers, null, null) }
                .serverSocketFactory.createServerSocket(0, 5, here)
        }
        val device = CastDevice.Chromecast("Living room", here, server.localPort)
        private var out: DataOutputStream? = null
        private var media = 0
        private var state = "IDLE"
        private var from = 0.0
        private var since = 0L
        private var level = 0.4
        private val at get() = from + if (state == "PLAYING") (System.nanoTime() - since) / 1e9 else 0.0

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) runCatching {
                    val socket = server.accept()
                    out = DataOutputStream(socket.outputStream)
                    val input = DataInputStream(socket.inputStream)
                    while (true) {
                        val (_, namespace, text) = ChromecastTarget.decode(ByteArray(input.readInt()).also(input::readFully))!!
                        hear(namespace, jsonMapper.readTree(text))
                    }
                }
            }
        }

        @Synchronized private fun say(from: String, namespace: String, text: String) {
            val bytes = ChromecastTarget.encode(from, "sender-0", namespace, text)
            out!!.writeInt(bytes.size); out!!.write(bytes); out!!.flush()
        }
        private fun receiver(running: Boolean = true) = say("receiver-0", "urn:x-cast:com.google.cast.receiver", """{"type":"RECEIVER_STATUS","status":{"applications":[${if (running) """{"appId":"CC1AD845","sessionId":"s1","transportId":"web-1"}""" else ""}],"volume":{"level":$level,"muted":false}}}""")
        private fun status(reason: String? = null) = say("web-1", "urn:x-cast:com.google.cast.media", """{"type":"MEDIA_STATUS","status":[{"mediaSessionId":$media,"playerState":"$state","currentTime":$at${reason?.let { ""","idleReason":"$it"""" } ?: ""},"media":{"duration":600.0}}]}""")
        private fun turn(to: String, time: Double = at) { from = time; since = System.nanoTime(); state = to }

        private fun hear(namespace: String, m: com.fasterxml.jackson.databind.JsonNode) {
            val type = m["type"].asText()
            if (type != "GET_STATUS" && type != "PING") got += type
            when (type) {
                "PING" -> say("receiver-0", namespace, """{"type":"PONG"}""")
                "LAUNCH" -> if (!asleep) receiver()
                "SET_VOLUME" -> { level = m["volume"]["level"].asDouble(); receiver() }
                "LOAD" -> {
                    loads.add(m)
                    if (refuse) return say("web-1", namespace, """{"type":"LOAD_FAILED"}""")
                    // News of the last one comes after the new one was asked for
                    if (media > 0) { state = "IDLE"; status("INTERRUPTED") }
                    media++; turn("PLAYING", m["currentTime"].asDouble()); status()
                }
                "PAUSE" -> { turn("PAUSED"); status() }
                "PLAY" -> { turn("PLAYING"); status() }
                "SEEK" -> { turn(state, m["currentTime"].asDouble()); status() }
                "STOP" -> if (namespace.endsWith("media")) { state = "IDLE"; status("CANCELLED") }
                "GET_STATUS" -> if (state != "IDLE") status()
            }
        }
        fun finish() { state = "IDLE"; status("FINISHED") }
        fun taken() = receiver(running = false)
        override fun close() { server.close(); folder.deleteRecursively() }
    }

    private suspend fun until(what: String, ms: Long = 8_000, check: () -> Boolean) = withTimeoutOrNull(ms) { while (!check()) delay(20) } ?: error("$what didn't happen")

    private fun casting(work: suspend (CastEngine, ClockEngine, MutableList<String>) -> Unit) = runBlocking {
        val said = CopyOnWriteArrayList<String>()
        withContext(Dispatchers.Main) {
            val here = ClockEngine()
            val engine = CastEngine(here, { if (it is CastDevice.Chromecast) ChromecastTarget(it) else DlnaTarget(it as CastDevice.Dlna) }, say = { said += it })
            try { work(engine, here, said) } finally { engine.disconnect() }
        }
    }

    @Test
    fun aVideoMovesToAChromecastAndBack() = casting { player, local, said ->
        FakeChromecast().use { tv ->
            player.titled("The Long Show")
            player.open(StreamSource("https://one.invalid/film.mp4"), 60_000)
            until("it plays here") { player.state.value.started }
            player.subtitles(SubtitleCues(listOf(SubtitleCue(0, 1_000, "Hi"))), 0)
            player.cast(tv.device)
            until("it plays there") { player.casting.value?.connected == true && player.state.value.let { it.playing && it.started && it.lengthMs == 600_000L } }
            assertFalse(local.state.value.playing, "not here too")
            val load = tv.loads.single()
            assertTrue(load["currentTime"].asDouble() in 59.0..62.0, "from where it was: $load")
            assertEquals("The Long Show" to "video/mp4", load["media"]["metadata"]["title"].asText() to load["media"]["contentType"].asText())
            assertEquals("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHi\n", withContext(Dispatchers.IO) { get(load["media"]["tracks"][0]["trackContentId"].asText()).text })
            assertEquals(40, player.state.value.volume)

            player.togglePause(); until("paused") { !player.state.value.playing }
            player.seekTo(300_000); until("it's there") { "SEEK" in tv.got && player.state.value.timeMs == 300_000L }
            player.setVolume(70); until("louder") { player.state.value.volume == 70 }
            player.togglePause(); until("plays on") { player.state.value.playing }
            // Subtitles come with the video, which goes on from the same place
            player.subtitles(null, 0); until("loaded again") { tv.loads.size == 2 }
            assertNull(tv.loads[1]["media"]["tracks"]); assertTrue(tv.loads[1]["currentTime"].asDouble() in 299.0..304.0)

            // The next episode, as the app opens it
            until("plays on") { player.state.value.playing }
            tv.finish(); until("the end") { player.state.value.ended }
            player.stop(); player.open(StreamSource("https://one.invalid/2.m3u8", mimeType = StreamSource.HLS), 0)
            until("the next one") { player.state.value.let { it.playing && !it.ended } && tv.loads.size == 3 }
            assertEquals(StreamSource.HLS, tv.loads[2]["media"]["contentType"].asText())
            assertEquals(1, local.opens.size, "none of that was opened here")

            player.seekTo(120_000); until("jumped") { player.state.value.timeMs >= 120_000 }
            player.disconnect()
            until("back here") { player.state.value.started && player.state.value.playing }
            assertTrue(local.opens.last().second >= 120_000, "${local.opens}")
            until("let go") { tv.got.count { it == "STOP" } >= 1 }
            assertEquals(emptyList(), said)
        }
    }

    @Test
    fun aSourceTheTvCantPlayMakesWayForTheNext() = casting { player, _, said ->
        FakeChromecast().use { tv ->
            tv.refuse = true
            // Chosen before there's a video
            player.cast(tv.device); until("connected") { player.casting.value?.connected == true }
            player.open(StreamSource("https://one.invalid/film.mkv"), 5_000)
            until("it says so") { player.state.value.error != null }
            tv.refuse = false
            player.open(StreamSource("https://one.invalid/film.mp4"), 5_000)
            until("the next one plays") { player.state.value.let { it.playing && it.error == null } }
            player.open(StreamSource("https://one.invalid/v", audio = StreamSource("https://one.invalid/a")), 0)
            assertNotNull(player.state.value.error, "two files at once")
            player.open(StreamSource("https://one.invalid/film.mp4"), 5_000)
            until("plays again") { player.state.value.playing }
            // Someone else casts to it: the video comes back here
            tv.taken()
            until("it's here") { player.casting.value == null }
            assertTrue(said.single().startsWith("Living room"), "$said")
        }
    }

    @Test
    fun stoppingWhileItConnectsLeavesNothingOpen() = casting { player, local, said ->
        fun listening() = Thread.getAllStackTraces().keys.any { it.name == "cast-relay" && it.isAlive }
        until("the earlier ones are gone") { !listening() }
        FakeChromecast().use { tv ->
            tv.asleep = true
            player.open(StreamSource("https://one.invalid/film.mp4"), 0)
            until("it plays here") { player.state.value.started }
            player.cast(tv.device)
            until("it's asked") { "LAUNCH" in tv.got }
            assertTrue(listening())
            player.disconnect()
            until("nothing listens any more") { !listening() }
            assertNull(player.casting.value)
            assertTrue(local.state.value.playing, "it went on here")
            assertEquals(emptyList(), said)
        }
    }

    @Test
    fun aTvThatIsOffSaysSo() = casting { player, local, said ->
        player.open(StreamSource("https://one.invalid/film.mp4"), 0)
        until("it plays here") { player.state.value.started }
        val port = java.net.ServerSocket(0).use { it.localPort }
        player.cast(CastDevice.Chromecast("Bedroom", here, port))
        until("it's told") { said.isNotEmpty() }
        assertNull(player.casting.value)
        assertTrue(local.state.value.playing, "it went on here")
    }

    @Test
    fun aVideoPlaysOnASmartTv() = casting { player, _, _ ->
        val got = CopyOnWriteArrayList<String>()
        var state = "NO_MEDIA_PRESENT"; var from = 0L; var since = 0L; var uri = ""
        fun at() = from + if (state == "PLAYING") (System.nanoTime() - since) / 1_000_000 else 0
        val tv = site { s ->
            s.createContext("/") { ex ->
                val action = ex.requestHeaders.getFirst("SOAPACTION").trim('"').substringAfter('#')
                val body = String(ex.requestBody.readBytes())
                if (!action.startsWith("Get")) got += action
                val answer = when (action) {
                    "SetAVTransportURI" -> { uri = CastDevices.tag(body, "CurrentURI")!!; state = "STOPPED"; from = 0; "" }
                    "Play" -> { state = "PLAYING"; since = System.nanoTime(); "" }
                    "Pause" -> { from = at(); state = "PAUSED_PLAYBACK"; "" }
                    "Seek" -> { from = DlnaTarget.millis(CastDevices.tag(body, "Target"))!!; since = System.nanoTime(); "" }
                    "Stop" -> { state = "STOPPED"; "" }
                    "SetVolume" -> ""
                    "GetVolume" -> "<CurrentVolume>25</CurrentVolume>"
                    "GetTransportInfo" -> "<CurrentTransportState>$state</CurrentTransportState>"
                    else -> "<TrackDuration>0:10:00</TrackDuration><RelTime>${DlnaTarget.clock(at())}</RelTime>"
                }
                val bytes = "<s:Envelope><s:Body><u:${action}Response>$answer</u:${action}Response></s:Body></s:Envelope>".toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
            }
        }
        val base = "http://127.0.0.1:${tv.address.port}"
        player.titled("Tom & <Ann>")
        player.open(StreamSource("https://one.invalid/film.mp4"), 90_000)
        until("it plays here") { player.state.value.started }
        player.cast(CastDevice.Dlna("Samsung", here, "$base/av", "$base/rc"))
        until("it plays there, from where it was") { player.state.value.let { it.playing && it.timeMs >= 88_000 && it.lengthMs == 600_000L } && "Seek" in got }
        assertTrue(uri.startsWith("http://127.0.0.1:") && uri.endsWith(".mp4"), uri)
        assertEquals(25, player.state.value.volume)
        player.togglePause(); until("paused") { !player.state.value.playing }
        player.setVolume(30); until("louder") { "SetVolume" in got }
        player.togglePause(); until("plays on") { player.state.value.playing }
        player.seekTo(590_000); until("near the end") { player.state.value.timeMs >= 590_000 }
        delay(1_200); state = "STOPPED"
        until("the end") { player.state.value.ended }
        assertNotNull(player.casting.value, "still connected, for the next episode")
        tv.stop(0)
    }
}
