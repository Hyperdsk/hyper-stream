package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.download.DownloadRequest
import com.lagradost.cloudstream4.desktop.download.DownloadStatus
import com.lagradost.cloudstream4.desktop.download.DownloadTracks
import com.lagradost.cloudstream4.desktop.download.TrackChoice
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.VlcPlayer
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Streams that keep their audio in a separate playlist (EXT-X-MEDIA TYPE=AUDIO), as the Disney
 * and Prime Video sources do. The library's downloader refuses them, so the app saves both tracks
 * and local playlists that tie them together.
 */
class SplitAudioHlsTest {
    // MPEG-TS packets start with 0x47
    private val video = List(3) { i -> ByteArray(188 * 40) { if (it % 188 == 0) 0x47 else (i * 17 + it).toByte() } }
    private val audio = List(4) { i -> ByteArray(188 * 10) { if (it % 188 == 0) 0x47 else (i * 5 + it).toByte() } }

    private fun HttpExchange.send(bytes: ByteArray, type: String = "application/octet-stream") {
        responseHeaders.set("Content-Type", type)
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun media(names: List<String>, duration: Double, init: String? = null) = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:${if (init != null) 6 else 3}")
        appendLine("#EXT-X-TARGETDURATION:${duration.toInt() + 1}")
        if (init != null) appendLine("#EXT-X-MAP:URI=\"$init\"")
        names.forEach { appendLine("#EXTINF:$duration,"); appendLine(it) }
        appendLine("#EXT-X-ENDLIST")
    }.toByteArray()

    private fun server() = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/split/master.m3u8") { ex ->
            val text = """
                #EXTM3U
                #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="eng",URI="subs/eng.m3u8"
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",LANGUAGE="eng",NAME="English",DEFAULT=YES,URI="a/0.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=400000,AUDIO="aac",RESOLUTION=854x480,SUBTITLES="subs"
                480p/index.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO="aac",RESOLUTION=1280x720,SUBTITLES="subs"
                720p/index.m3u8
            """.trimIndent()
            ex.send(text.toByteArray(), "application/vnd.apple.mpegurl")
        }
        createContext("/split/720p/index.m3u8") { it.send(media(video.indices.map { i -> "v$i.jpg" }, 4.0)) }
        createContext("/split/480p/index.m3u8") { it.send(media(listOf("missing.ts"), 4.0)) }
        video.indices.forEach { i -> createContext("/split/720p/v$i.jpg") { it.send(video[i]) } }
        createContext("/split/a/0.m3u8") { it.send(media(audio.indices.map { i -> "s$i.js" }, 3.0)) }
        audio.indices.forEach { i -> createContext("/split/a/s$i.js") { it.send(audio[i]) } }
        createContext("/split/subs/eng.m3u8") { it.send(media(listOf("eng.vtt"), 99999.0)) }
        createContext("/split/subs/eng.vtt") { it.send("WEBVTT\n\n00:00.000 --> 00:01.000\nHello\n".toByteArray(), "text/vtt") }
        start()
    }

    private class Provider(private val base: String) : MainAPI() {
        override var name = "SplitTest"
        override var mainUrl = base
        override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
            callback(newExtractorLink(name, "Split", "$base/split/master.m3u8", ExtractorLinkType.M3U8) { quality = 720 })
            return true
        }
    }

    @Test
    fun savesVideoAndSeparateAudioAsAPlayablePackage() = runBlocking {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-split").toString())
        val folder = Files.createTempDirectory("cs-downloads-split").toFile()
        SettingsStore.update { it.copy(downloadFolder = folder.path) }
        val server = server()
        val base = "http://127.0.0.1:${server.address.port}"
        APIHolder.allProviders.add(Provider(base).apply { sourcePlugin = "test-split" })
        try {
            val episode = PlayableEpisode("movie", null, null, null)
            DownloadManager.enqueue(DownloadRequest("SplitTest", "$base/movie", "Split Movie", null, null, episode))
            val id = DownloadManager.idFor("SplitTest", "movie")
            val entry = withTimeout(60_000) {
                DownloadManager.entries.first { list -> list.any { it.id == id && (it.status == DownloadStatus.Completed || it.status == DownloadStatus.Failed) } }
            }.first { it.id == id }
            assertEquals(DownloadStatus.Completed, entry.status, entry.error)
            assertTrue(entry.isPackage, "saved as ${entry.filePath}")
            val dir = entry.file!!.parentFile
            assertEquals(entry.bytesDone, entry.bytesTotal, "the estimated size ends up exact")
            assertEquals(1_000 + 160_000, DownloadManager.expectedBytes(100, 1.0, 10.0) + DownloadManager.expectedBytes(0, 0.0, 10.0))

            // The 720p variant (the best), whole, and every audio segment
            assertEquals(video.sumOf { it.size }.toLong(), File(dir, "video.ts").length())
            assertEquals(audio.sumOf { it.size }.toLong(), File(dir, "audio-0.ts").length())
            val videoPlaylist = File(dir, "video.m3u8").readText()
            assertTrue("#EXT-X-BYTERANGE:${video[0].size}@0" in videoPlaylist, videoPlaylist)
            assertTrue("#EXT-X-BYTERANGE:${video[1].size}@${video[0].size}" in videoPlaylist, videoPlaylist)
            val master = entry.file!!.readText()
            assertTrue("TYPE=AUDIO" in master && "URI=\"audio-0.m3u8\"" in master && "RESOLUTION=1280x720" in master, master)
            assertEquals(entry.sizeOnDisk, dir.listFiles()!!.sumOf { it.length() })

            // The playlist's subtitles are saved next to it
            assertTrue(entry.subtitles.any { File(it).readText().contains("Hello") }, "subtitles: ${entry.subtitles}")

            // Moving the download carries the whole package, and it is still recognised as one
            // Canonical: on macOS the temp path is /var/..., which resolves to /private/var/...
            val destination = Files.createTempDirectory("cs-split-moved").toFile().canonicalFile
            assertEquals(1, DownloadManager.move(listOf(id), destination).moved)
            val moved = DownloadManager.entry("SplitTest", "movie")!!
            assertTrue(moved.isPackage, "saved as ${moved.filePath}")
            assertTrue(moved.file!!.exists())
            assertTrue(moved.file!!.path.startsWith(destination.canonicalPath), moved.file!!.path)
            assertFalse(dir.exists(), "the old package folder is removed")
            assertFalse(File(folder, "Split Movie").exists(), "the old title folder is empty and removed")

            // A folder from an earlier version, with real tracks: becomes one video, subtitles and all
            val old = moved.file!!.parentFile!!
            fun clip(name: String, to: String) = File(old, to).writeBytes(checkNotNull(javaClass.getResourceAsStream("/mkv/$name")).readBytes())
            DownloadManager.combineOldDownloads()
            kotlinx.coroutines.delay(1_000)
            assertTrue(DownloadManager.entry("SplitTest", "movie")!!.isPackage, "one that can't be combined stays")
            clip("h264.ts", "video.ts")
            clip("aac.ts", "audio-0.ts")
            DownloadManager.combineOldDownloads()
            val one = withTimeout(20_000) { DownloadManager.entries.first { l -> l.any { it.id == id && it.file?.extension == "mkv" } } }.first { it.id == id }
            withTimeout(5_000) { while (old.exists()) kotlinx.coroutines.delay(50) }
            assertEquals(listOf(one.file!!.name), one.file!!.parentFile.list()!!.toList())
            assertTrue(one.file!!.readBytes().toString(Charsets.ISO_8859_1).let { "Hello" in it && "English" in it })
            withTimeout(5_000) { while (DownloadManager.move(listOf(id), folder).moved == 0) kotlinx.coroutines.delay(50) }

            DownloadManager.delete(id)
            withTimeout(5_000) { while (File(folder, "Split Movie").exists()) kotlinx.coroutines.delay(20) }
        } finally {
            APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll { it.sourcePlugin == "test-split" } }
            server.stop(0)
        }
    }

    @Test
    fun savesTheInitSegmentsOfAFragmentedMp4Package() = runBlocking {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-fmp4").toString())
        val folder = Files.createTempDirectory("cs-downloads-fmp4").toFile()
        SettingsStore.update { it.copy(downloadFolder = folder.path) }
        val videoInit = "ftyp-video-init".encodeToByteArray()
        val audioInit = "ftyp-audio-init".encodeToByteArray()
        val videoSegments = List(2) { i -> ByteArray(256) { (i + it).toByte() } }
        val audioSegments = List(2) { i -> ByteArray(192) { (i * 3 + it).toByte() } }
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/fmp4/master.m3u8") { ex ->
                val text = """
                    #EXTM3U
                    #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",LANGUAGE="eng",NAME="English",DEFAULT=YES,URI="audio.m3u8"
                    #EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO="aac",RESOLUTION=1280x720
                    720p/index.m3u8
                """.trimIndent()
                ex.send(text.toByteArray(), "application/vnd.apple.mpegurl")
            }
            createContext("/fmp4/720p/index.m3u8") {
                it.send(media(videoSegments.indices.map { i -> "v$i.m4s" }, 4.0, init = "init.mp4"))
            }
            createContext("/fmp4/720p/init.mp4") { it.send(videoInit) }
            videoSegments.indices.forEach { i -> createContext("/fmp4/720p/v$i.m4s") { it.send(videoSegments[i]) } }
            createContext("/fmp4/audio.m3u8") {
                it.send(media(audioSegments.indices.map { i -> "s$i.m4s" }, 3.0, init = "init.mp4"))
            }
            createContext("/fmp4/audio/init.mp4") { it.send(audioInit) }
            // The audio playlist's relative init segment resolves to /fmp4/init.mp4
            createContext("/fmp4/init.mp4") { it.send(audioInit) }
            audioSegments.indices.forEach { i -> createContext("/fmp4/s$i.m4s") { it.send(audioSegments[i]) } }
            start()
        }
        val base = "http://127.0.0.1:${server.address.port}"
        val provider = object : MainAPI() {
            override var name = "Fmp4Test"
            override var mainUrl = base
            override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
                callback(newExtractorLink(name, "Fmp4", "$base/fmp4/master.m3u8", ExtractorLinkType.M3U8) { quality = 720 })
                return true
            }
        }.apply { sourcePlugin = "test-fmp4" }
        APIHolder.allProviders.add(provider)
        try {
            val episode = PlayableEpisode("fmp4", null, null, null)
            DownloadManager.enqueue(DownloadRequest("Fmp4Test", "$base/movie", "Fmp4 Movie", null, null, episode))
            val id = DownloadManager.idFor("Fmp4Test", "fmp4")
            val entry = withTimeout(60_000) {
                DownloadManager.entries.first { list -> list.any { it.id == id && (it.status == DownloadStatus.Completed || it.status == DownloadStatus.Failed) } }
            }.first { it.id == id }
            assertEquals(DownloadStatus.Completed, entry.status, entry.error)
            val dir = entry.file!!.parentFile

            assertEquals(videoInit.toList(), File(dir, "video.init").readBytes().toList())
            assertEquals(audioInit.toList(), File(dir, "audio-0.init").readBytes().toList())
            assertEquals(videoSegments.sumOf { it.size }.toLong(), File(dir, "video.mp4").length())
            assertEquals(audioSegments.sumOf { it.size }.toLong(), File(dir, "audio-0.mp4").length())
            val videoPlaylist = File(dir, "video.m3u8").readText()
            assertTrue("#EXT-X-MAP:URI=\"video.init\"" in videoPlaylist, videoPlaylist)
            assertTrue("#EXT-X-BYTERANGE:${videoSegments[0].size}@0" in videoPlaylist, videoPlaylist)
            assertTrue("#EXT-X-MAP:URI=\"audio-0.init\"" in File(dir, "audio-0.m3u8").readText())

            DownloadManager.delete(id)
        } finally {
            APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll { it.sourcePlugin == "test-fmp4" } }
            server.stop(0)
        }
    }

    @Test
    fun oneFileWithTheChosenLanguagesInside() = runBlocking {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-lang").toString())
        val folder = Files.createTempDirectory("cs-downloads-lang").toFile()
        val before = SettingsStore.state.value
        SettingsStore.update { it.copy(downloadFolder = folder.path, audioLanguage = "hindi", downloadAudio = setOf("all"), downloadSubtitles = setOf("english"), askDownloadTracks = false) }
        fun clip(name: String) = checkNotNull(javaClass.getResourceAsStream("/mkv/$name")).readBytes()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/master.m3u8") { ex ->
                val text = """
                    #EXTM3U
                    #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="eng",URI="eng.m3u8"
                    #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="Hindi",LANGUAGE="hin",URI="hin.m3u8"
                    #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",LANGUAGE="eng",NAME="[1] English",DEFAULT=YES,URI="aac.m3u8"
                    #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",LANGUAGE="hin",NAME="[2] Hindi",DEFAULT=NO,URI="eac3.m3u8"
                    #EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO="aac",RESOLUTION=160x90,SUBTITLES="subs"
                    h264.m3u8
                """.trimIndent()
                ex.send(text.toByteArray(), "application/vnd.apple.mpegurl")
            }
            for (name in listOf("h264", "aac", "eac3")) {
                createContext("/$name.m3u8") { it.send(media(listOf("$name.ts"), 6.0)) }
                createContext("/$name.ts") { it.send(clip("$name.ts")) }
            }
            for (name in listOf("eng", "hin")) {
                createContext("/$name.m3u8") { it.send(media(listOf("$name.vtt"), 6.0)) }
                createContext("/$name.vtt") { it.send("WEBVTT\n\n00:01.000 --> 00:02.000\nLine in $name\n".toByteArray(), "text/vtt") }
            }
            start()
        }
        val base = "http://127.0.0.1:${server.address.port}"
        val provider = object : MainAPI() {
            override var name = "LangTest"
            override var mainUrl = base
            override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
                callback(newExtractorLink(name, "Lang", "$base/master.m3u8", ExtractorLinkType.M3U8) { quality = 720 })
                return true
            }
        }.apply { sourcePlugin = "test-lang" }
        APIHolder.allProviders.add(provider)
        fun start(movie: String, parent: String = movie): String {
            DownloadManager.enqueue(DownloadRequest("LangTest", "$base/$parent", parent, null, null, PlayableEpisode(movie, null, null, null)))
            return DownloadManager.idFor("LangTest", movie)
        }
        suspend fun finished(id: String): File {
            val entry = withTimeout(60_000) {
                DownloadManager.entries.first { list -> list.any { it.id == id && (it.status == DownloadStatus.Completed || it.status == DownloadStatus.Failed) } }
            }.first { it.id == id }
            assertEquals(DownloadStatus.Completed, entry.status, entry.error)
            return entry.file!!
        }
        fun File.has(text: String) = text in readBytes().toString(Charsets.ISO_8859_1)
        try {
            val all = finished(start("all"))
            assertEquals("mkv", all.extension)
            assertEquals(listOf(all.name), all.parentFile.list()!!.toList(), "only the video is in the folder")
            assertTrue(all.has("[1] English") && all.has("[2] Hindi") && all.has("Line in eng") && !all.has("Line in hin"))
            // The app keeps the subtitles for drawing them itself, and they go with the download
            val entry = DownloadManager.entry("LangTest", "all")!!
            val copy = File(entry.subtitles.single())
            assertTrue(copy.isFile && DownloadManager.isInsideVideo(copy), "$copy")
            DownloadManager.delete(entry.id)
            withTimeout(5_000) { while (copy.exists() || all.exists()) kotlinx.coroutines.delay(20) }

            SettingsStore.update { it.copy(downloadAudio = setOf("hindi"), downloadSubtitles = emptySet()) }
            val hindi = finished(start("hindi"))
            assertTrue(hindi.has("[2] Hindi") && !hindi.has("[1] English") && !hindi.has("Line in"))

            // Several languages, one of which the stream doesn't have
            SettingsStore.update { it.copy(downloadAudio = setOf("hindi", "english", "tamil"), downloadSubtitles = setOf("hindi", "english")) }
            val several = finished(start("several"))
            assertTrue(listOf("[1] English", "[2] Hindi", "Line in eng", "Line in hin").all { several.has(it) })

            // Only languages the stream doesn't have: its usual one
            SettingsStore.update { it.copy(downloadAudio = setOf("tamil"), downloadSubtitles = emptySet()) }
            val usual = finished(start("usual"))
            assertTrue(usual.has("[1] English") && !usual.has("[2] Hindi"))

            // Asked: one answer for both episodes of the title
            SettingsStore.update { it.copy(askDownloadTracks = true) }
            val ids = listOf(start("ep1", "Show"), start("ep2", "Show"))
            val question = withTimeout(30_000) { DownloadTracks.question.first { it != null } }!!
            assertEquals(listOf("[1] English", "[2] Hindi"), question.audio)
            assertEquals(listOf("English", "Hindi"), question.subtitles)
            assertEquals(1, question.others)
            DownloadTracks.answer(question, TrackChoice(setOf("[2] Hindi"), setOf("Hindi"), forWholeTitle = true))
            for (id in ids) finished(id).let { assertTrue(it.has("[2] Hindi") && !it.has("[1] English") && it.has("Line in hin")) }
            assertEquals(null, DownloadTracks.question.value)
        } finally {
            SettingsStore.update { before }
            // An open question would cover the app in other tests
            DownloadManager.entries.value.filter { it.apiName == "LangTest" }.forEach { DownloadManager.delete(it.id) }
            APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll { it.sourcePlugin == "test-lang" } }
            server.stop(0)
        }
    }

    @Test
    fun whatIsHereCanBeWatchedBeforeTheRest() = runBlocking {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-half").toString())
        val folder = Files.createTempDirectory("cs-downloads-half").toFile()
        val before = SettingsStore.state.value
        SettingsStore.update { it.copy(downloadFolder = folder.path, askDownloadTracks = false) }
        fun clip(name: String) = checkNotNull(javaClass.getResourceAsStream("/mkv/$name")).readBytes()
        val online = java.util.concurrent.atomic.AtomicBoolean(false)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/half.m3u8") {
                it.send("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",LANGUAGE=\"hin\",NAME=\"Hindi\",DEFAULT=YES,URI=\"aac.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"a\",RESOLUTION=160x90\nh264.m3u8\n".toByteArray())
            }
            for (name in listOf("h264", "aac")) {
                createContext("/$name.m3u8") { it.send(media((0 until 10).map { i -> "$name/$i.ts" }, 6.0)) }
                createContext("/$name/") { ex ->
                    // The internet goes after 36 of the 60 seconds
                    val part = ex.requestURI.path.substringAfterLast('/').substringBefore('.').toInt()
                    if (part >= 6 && !online.get()) { ex.sendResponseHeaders(503, -1); ex.close() } else ex.send(clip("$name.ts"))
                }
            }
            start()
        }
        val base = "http://127.0.0.1:${server.address.port}"
        val provider = object : MainAPI() {
            override var name = "HalfTest"
            override var mainUrl = base
            override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
                callback(newExtractorLink(name, "Half", "$base/half.m3u8", ExtractorLinkType.M3U8) { quality = 720 })
                return true
            }
        }.apply { sourcePlugin = "test-half" }
        APIHolder.allProviders.add(provider)
        try {
            val film = PlayableEpisode("half", null, null, null)
            DownloadManager.enqueue(DownloadRequest("HalfTest", "$base/film", "Half Film", null, null, film))
            val id = DownloadManager.idFor("HalfTest", "half")
            withTimeout(60_000) { DownloadManager.entries.first { l -> l.any { it.id == id && it.status == DownloadStatus.Failed } } }

            val part = DownloadManager.unfinished("HalfTest", "half")!!
            assertEquals(0.6, part.share, 0.01)
            assertEquals(36_000, part.playableMs)
            for (name in listOf("video", "audio-0")) assertEquals(6, File(part.file.parentFile, "$name.m3u8").readLines().count { it.startsWith("#EXTINF") }, name)

            val engine = PlayerModelTest.FakeEngine()
            val model = com.lagradost.cloudstream4.desktop.ui.PlayerModel(
                com.lagradost.cloudstream4.desktop.ui.PlayRequest("HalfTest", "$base/film", "Half Film", null, null, listOf(film), 0, startMs = 50_000, unfinished = true), engine,
            )
            withTimeout(5_000) { while (engine.currentUrl == null) kotlinx.coroutines.delay(20) }
            assertTrue(engine.currentUrl!!.endsWith("master.m3u8"), engine.currentUrl)
            assertEquals(listOf(6_000L), engine.opens, "starts inside what's here")

            // Its end isn't the film's: not watched, and the length is the whole film's
            engine.state.value = engine.state.value.copy(timeMs = 36_000, lengthMs = 36_000, started = true, ended = true)
            kotlinx.coroutines.delay(300)
            val progress = com.lagradost.cloudstream4.desktop.data.LibraryStore.state.value.progress("HalfTest", "half")!!
            assertFalse(progress.finished)
            assertEquals(36_000L to 60_000L, progress.positionMs to progress.durationMs)

            // The rest arrives while it plays: the tracks stay until the player is closed
            online.set(true)
            DownloadManager.resume(id)
            withTimeout(30_000) { DownloadManager.entries.first { l -> l.any { it.id == id && it.segmentsDone == 20 } } }
            kotlinx.coroutines.delay(1_500)
            assertTrue(part.file.exists() && DownloadManager.entry("HalfTest", "half")!!.isPackage)
            model.dispose()
            withTimeout(20_000) { DownloadManager.entries.first { l -> l.any { it.id == id && it.status == DownloadStatus.Completed } } }
            assertEquals("mkv", DownloadManager.entry("HalfTest", "half")!!.file!!.extension)
            assertFalse(part.file.exists())
            DownloadManager.delete(id)
        } finally {
            SettingsStore.update { before }
            com.lagradost.cloudstream4.desktop.data.LibraryStore.clearHistory()
            APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll { it.sourcePlugin == "test-half" } }
            server.stop(0)
        }
    }

    /**
     * Downloads a real split stream and keeps the package, printing where it is. Opt-in:
     * CLOUDSTREAM_SPLIT_URL is the master playlist, CLOUDSTREAM_SPLIT_OUT the download folder.
     */
    @Test
    fun downloadsARealSplitStream() = runBlocking {
        val url = System.getenv("CLOUDSTREAM_SPLIT_URL") ?: return@runBlocking
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-split-real").toString())
        SettingsStore.update { it.copy(downloadFolder = System.getenv("CLOUDSTREAM_SPLIT_OUT") ?: Files.createTempDirectory("cs-split-out").toString()) }
        val provider = object : MainAPI() {
            override var name = "SplitReal"
            override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
                callback(newExtractorLink(name, "Split", url, ExtractorLinkType.M3U8) { quality = 720 })
                return true
            }
        }.apply { sourcePlugin = "test-split-real" }
        APIHolder.allProviders.add(provider)
        try {
            DownloadManager.enqueue(DownloadRequest("SplitReal", "real", "Real Split", null, null, PlayableEpisode("real", null, null, null)))
            val id = DownloadManager.idFor("SplitReal", "real")
            val entry = withTimeout(300_000) {
                DownloadManager.entries.first { list -> list.any { it.id == id && (it.status == DownloadStatus.Completed || it.status == DownloadStatus.Failed) } }
            }.first { it.id == id }
            assertEquals(DownloadStatus.Completed, entry.status, entry.error)
            println("PACKAGE ${entry.filePath}")
        } finally {
            APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll { it.sourcePlugin == "test-split-real" } }
        }
    }

    /**
     * Plays a real package with VLC, with sound. Opt-in: CLOUDSTREAM_VLC_HLSPKG points at a
     * master.m3u8 made by the downloader.
     */
    @Test
    fun vlcPlaysAPackageWithItsAudio() = runBlocking {
        val path = System.getenv("CLOUDSTREAM_VLC_HLSPKG") ?: return@runBlocking
        val player = VlcPlayer.create() ?: return@runBlocking println("No VLC")
        try {
            player.open(StreamSource(File(path).toPath().toUri().toString()), startMs = 0)
            val playing = withTimeoutOrNull(20_000) { player.state.first { it.timeMs > 2_000 } }
            println("VLC state: $playing")
            assertTrue(playing != null, "VLC played the package")
            val withAudio = withTimeoutOrNull(5_000) { player.state.first { s -> s.audioTracks.any { it.id >= 0 } } }
            println("Audio tracks: ${withAudio?.audioTracks}")
            assertTrue(withAudio != null, "VLC found the audio track")
            player.seekTo(6_000)
            val seeked = withTimeoutOrNull(10_000) { player.state.first { it.timeMs >= 7_000 } }
            assertTrue(seeked != null, "seeking works")
        } finally {
            player.release()
        }
    }
}
