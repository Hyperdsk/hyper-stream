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
import com.lagradost.cloudstream4.desktop.download.SmartDownloads
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.PlayerModel
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Downloads that follow what is watched, from a local server, with a fake player. */
class SmartDownloadsTest {
    private class Site(override var name: String, private val port: Int) : MainAPI() {
        override var mainUrl = "https://example.invalid"
        override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
            callback(newExtractorLink("s", "s", "http://127.0.0.1:$port/$data.mp4", ExtractorLinkType.VIDEO) { quality = 720 })
            return true
        }
    }

    private suspend fun completed(api: String, data: String) = withTimeout(20_000) {
        DownloadManager.entries.first { DownloadManager.entry(api, data)?.status == DownloadStatus.Completed }
        DownloadManager.entry(api, data)!!
    }

    @Test
    fun nextIsFetchedAndTheWatchedOneGoesOnceClosed() = runBlocking {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { ex ->
                ex.responseHeaders.set("Content-Type", "video/mp4")
                ex.sendResponseHeaders(200, 200_000)
                runCatching { ex.responseBody.use { it.write(ByteArray(200_000) { 7 }) } }
            }
            start()
        }
        try {
            APIHolder.allProviders.add(Site("Smart", server.address.port))
            SettingsStore.update { it.copy(downloadFolder = Files.createTempDirectory("cs-smart").toString(), downloadNext = false, deleteWatchedDownloads = false) }
            val episodes = (1..3).map { PlayableEpisode("ep$it", null, 1, it) }
            DownloadManager.enqueue(DownloadRequest("Smart", "https://example.invalid/show", "Show", null, null, episodes[0]))
            val first = completed("Smart", "ep1")

            suspend fun watch(toMs: Long) {
                val engine = PlayerModelTest.FakeEngine()
                val model = PlayerModel(PlayRequest("Smart", "https://example.invalid/show", "Show", null, null, episodes, 0), engine)
                // Opening the file starts from 0, so only then to where it's watched to
                withTimeout(10_000) { while (engine.opens.isEmpty()) delay(10) }
                delay(50)
                engine.state.update { it.copy(timeMs = toMs, lengthMs = 1_000_000, playing = true, buffering = false) }
                model.saveProgress()
                delay(100)
                assertTrue(first.file!!.exists(), "never while it's open")
                model.dispose()
            }

            // Off: watching changes nothing
            watch(990_000)
            assertNull(DownloadManager.entry("Smart", "ep2"))

            SettingsStore.update { it.copy(downloadNext = true, deleteWatchedDownloads = true) }
            // Left half way: not watched
            watch(500_000)
            assertNull(DownloadManager.entry("Smart", "ep2"))
            SmartDownloads.cleanUp()
            assertNotNull(DownloadManager.entry("Smart", "ep1"))

            watch(990_000)
            completed("Smart", "ep2")
            assertNull(DownloadManager.entry("Smart", "ep3"), "one at a time")
            withTimeout(15_000) { DownloadManager.entries.first { DownloadManager.entry("Smart", "ep1") == null } }
            delay(300)
            assertFalse(first.file!!.exists())
            assertNotNull(DownloadManager.entry("Smart", "ep2"), "not watched yet")
        } finally {
            server.stop(0)
        }
        Unit
    }

    @Test
    fun downloadsWaitForWifiAndGoOnByThemselves() = runBlocking {
        // Slow enough (4 s) not to be done when its progress, told once a second, is first seen
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { ex ->
                val start = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                ex.responseHeaders.set("Content-Type", "video/mp4")
                if (start > 0) ex.responseHeaders.set("Content-Range", "bytes $start-1999999/2000000")
                ex.sendResponseHeaders(if (start > 0) 206 else 200, 2_000_000L - start)
                runCatching { ex.responseBody.use { out -> repeat((2_000_000 - start) / 50_000) { out.write(ByteArray(50_000) { 7 }); out.flush(); Thread.sleep(100) }; out.write(ByteArray((2_000_000 - start) % 50_000)) } }
            }
            executor = java.util.concurrent.Executors.newCachedThreadPool()
            start()
        }
        try {
            APIHolder.allProviders.add(Site("Wifi", server.address.port))
            SettingsStore.update { it.copy(downloadFolder = Files.createTempDirectory("cs-wifi").toString(), downloadOnWifiOnly = true, downloadConnections = 1) }
            DownloadManager.enqueue(DownloadRequest("Wifi", "u", "Film", null, null, PlayableEpisode("film", null, null, null)))
            withTimeout(10_000) { DownloadManager.entries.first { (DownloadManager.entry("Wifi", "film")?.bytesDone ?: 0) > 100_000 } }
            DownloadManager.networkChanged(metered = true)
            assertTrue(DownloadManager.waitingForWifi.value)
            assertFalse(DownloadManager.anyActive)
            delay(1_500)
            val held = DownloadManager.entry("Wifi", "film")!!
            assertEquals(DownloadStatus.Queued, held.status)
            delay(500)
            assertEquals(held.bytesDone, DownloadManager.entry("Wifi", "film")!!.bytesDone, "nothing over mobile data")
            DownloadManager.networkChanged(metered = false)
            assertEquals(2_000_000L, completed("Wifi", "film").file!!.length())
        } finally {
            DownloadManager.networkChanged(metered = false)
            server.stop(0)
        }
    }
}
