package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.player.OnlineSubtitles
import com.lagradost.cloudstream4.desktop.player.SubtitleFiles
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Issue #7: subtitles from a file, from OpenSubtitles, and DNS over HTTPS. */
class SubtitleSourcesTest {
    private val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()

    @Test
    fun aPickedSrtIsKept() = runBlocking {
        val file = SubtitleFiles.fromPicked("movie.srt", srt)
        assertEquals("srt", file.extension)
        assertEquals(String(srt), file.readText())
    }

    @Test
    fun aPickedZipIsUnpacked() = runBlocking {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("readme.txt")); z.write("hi".toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("movie.en.srt")); z.write(srt); z.closeEntry()
            }
        }.toByteArray()
        val file = SubtitleFiles.fromPicked("subs.zip", zip)
        assertEquals("srt", file.extension)
        assertEquals(String(srt), file.readText())
    }

    @Test
    fun aMicroDvdSubIsTakenByItsName() = runBlocking {
        val file = SubtitleFiles.fromPicked("movie.sub", "{1}{50}Hello\n".toByteArray())
        assertEquals("sub", file.extension)
    }

    @Test
    fun somethingElseIsRefused() = runBlocking {
        assertFailsWith<IOException> { SubtitleFiles.fromPicked("page.srt", "<html><body>Not found</body></html>".toByteArray()) }
        assertFailsWith<IOException> { SubtitleFiles.fromPicked("notes.txt", "just some text".toByteArray()) }
        Unit
    }

    @Test
    fun openSubtitlesLanguagesHaveNames() {
        assertEquals("English", OnlineSubtitles.languageName("eng"))
        assertEquals("Portuguese (Brazil)", OnlineSubtitles.languageName("pob"))
        assertEquals("German", OnlineSubtitles.languageName("ger"))
        assertEquals("Arabic", OnlineSubtitles.languageName("ara"))
        assertEquals("Unknown", OnlineSubtitles.languageName(null))
        assertEquals("XYZ", OnlineSubtitles.languageName("xyz"))
    }

    @Test
    fun theDnsChoiceIsSetOnTheSharedClient() {
        val before = app.baseClient.dns
        SettingsStore.update { it.copy(dnsOverHttps = "Cloudflare") }
        try {
            SecureDns.start(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
            assertTrue(app.baseClient.dns is okhttp3.dnsoverhttps.DnsOverHttps)
            SettingsStore.update { it.copy(dnsOverHttps = null) }
            assertEquals(before, app.baseClient.dns)
        } finally {
            SettingsStore.update { it.copy(dnsOverHttps = null) }
        }
    }

    // Not on CI: OpenSubtitles' answers change without a code change
    private fun online(url: String) = System.getenv("CI") == null && runCatching {
        URI(url).toURL().openConnection().apply { connectTimeout = 4000 }.connect()
    }.isSuccess

    private val api = object : MainAPI() {
        override var name = "SubtitleTest"
        override var mainUrl = "https://example.com"
    }

    @Test
    fun pagesLoadThroughEachResolver() = runBlocking {
        org.junit.Assume.assumeTrue("not online, or running on CI", online("https://cloudflare-dns.com/"))
        try {
            for (r in SecureDns.resolvers) {
                SettingsStore.update { it.copy(dnsOverHttps = r.name) }
                SecureDns.start(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
                val addresses = runCatching { app.baseClient.dns.lookup("github.com") }
                println("${r.name}: ${addresses.getOrNull()?.firstOrNull() ?: addresses.exceptionOrNull()}")
                assertTrue(addresses.getOrNull().orEmpty().isNotEmpty(), "${r.name} didn't resolve github.com")
            }
            assertEquals(200, app.get("https://github.com/").code)
        } finally {
            SettingsStore.update { it.copy(dnsOverHttps = null) }
        }
    }

    @Test
    fun findsSubtitlesOnOpenSubtitles() = runBlocking {
        LibrarySetup.init()
        org.junit.Assume.assumeTrue("OpenSubtitles not reachable, or running on CI", online("https://opensubtitles-v3.strem.io/"))
        val series = api.newTvSeriesLoadResponse("Breaking Bad", "https://example.com/bb", TvType.TvSeries, emptyList()) {
            addImdbId("tt0903747")
        }
        val episode = OnlineSubtitles.search(series, PlayableEpisode("bb-1-1", null, 1, 1), "english")
        println("Breaking Bad S01E01: ${episode.size}, first ${episode.firstOrNull()?.lang}")
        assertTrue(episode.isNotEmpty())
        assertEquals("English", episode.first().lang, "the remembered language comes first")

        // A movie with no id given: found on IMDb by its name and year
        val movie = api.newMovieLoadResponse("The Matrix", "https://example.com/matrix", TvType.Movie, "matrix") { year = 1999 }
        val subs = OnlineSubtitles.search(movie, PlayableEpisode("matrix", null, null, null), null)
        assertTrue(subs.isNotEmpty())
        // And a picked one downloads as a real subtitle
        val file = SubtitleFiles.fetch(subs.first())
        assertNotEquals(0L, file.length())
    }
}
