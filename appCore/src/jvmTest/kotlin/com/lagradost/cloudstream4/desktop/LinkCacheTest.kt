package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.newAudioFile
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.data.CachedLink
import com.lagradost.cloudstream4.desktop.data.CachedLinks
import com.lagradost.cloudstream4.desktop.data.LinkCache
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinkCacheTest {
    @Test
    fun theSoundOfAVideoWithoutItsOwnIsKept() = runBlocking {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-cache").toString())
        suspend fun youtube(expire: Long) = newExtractorLink("YouTube", "YouTube H264", "https://r1.googlevideo.com/videoplayback?expire=$expire&itag=137", ExtractorLinkType.VIDEO) {
            audioTracks = listOf(newAudioFile("https://r1.googlevideo.com/videoplayback?itag=140") { headers = mapOf("X" to "1") })
        }
        val now = System.currentTimeMillis() / 1000
        LinkCache.put("Api", "sound", listOf(youtube(now + 3600)), emptyList(), null)
        val restored = LinkCache.get("Api", "sound")!!.links.single().toLink()
        assertEquals("https://r1.googlevideo.com/videoplayback?itag=140", restored.audioTracks.single().url)
        assertEquals(mapOf("X" to "1"), restored.audioTracks.single().headers)

        LinkCache.put("Api", "expired", listOf(youtube(now - 60)), emptyList(), null)
        assertNull(LinkCache.get("Api", "expired"), "expired links are searched for again")

        // As versions before this one saved them
        val old = jsonMapper.readTree(jsonMapper.writeValueAsString(CachedLink.of(youtube(now + 3600)))) as com.fasterxml.jackson.databind.node.ObjectNode
        old.remove("audio")
        assertNull(jsonMapper.treeToValue(old, CachedLink::class.java).audio)
    }

    @Test
    fun keepsSourcesAndTheLinkThatPlayed() = runBlocking {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-cache").toString())
        val a = newExtractorLink("Bollyflix", "GDFlix[Cloud] 1080p", "https://a.example/v.mkv", ExtractorLinkType.VIDEO) {
            quality = 1080; referer = "https://ref.example/"; headers = mapOf("X-Token" to "1")
        }
        val b = newExtractorLink("MovieBox", "Original", "https://b.example/v.m3u8", ExtractorLinkType.M3U8) { quality = 720 }
        val sub = newSubtitleFile("English", "https://s.example/en.srt") { headers = mapOf("Referer" to "https://s.example") }

        LinkCache.put("Api", "episode-1", listOf(a, b), listOf(sub), lastPlayedUrl = null)
        LinkCache.markPlayed("Api", "episode-1", b.url)

        val cached = LinkCache.get("Api", "episode-1")!!
        assertEquals(listOf(a.url, b.url), cached.links.map { it.url })
        assertEquals(b.url, cached.lastPlayedUrl)
        val restored = cached.links.first().toLink()
        assertEquals(1080, restored.quality)
        assertEquals("https://ref.example/", restored.referer)
        assertEquals(mapOf("X-Token" to "1"), restored.headers)
        assertEquals(ExtractorLinkType.M3U8, cached.links[1].toLink().type)
        assertEquals(mapOf("Referer" to "https://s.example"), cached.subtitles.single().toSubtitle().headers)

        // A new search keeps what played last unless told otherwise
        LinkCache.put("Api", "episode-1", listOf(a, b), emptyList(), lastPlayedUrl = null)
        assertEquals(b.url, LinkCache.get("Api", "episode-1")!!.lastPlayedUrl)

        assertNull(LinkCache.get("Api", "episode-2"))
        LinkCache.remove("Api", "episode-1")
        assertNull(LinkCache.get("Api", "episode-1"))
    }

    @Test
    fun aStoppedSearchIsKeptButDoesNotReplaceAWholeOne() = runBlocking {
        suspend fun links(vararg names: String) = names.map { newExtractorLink(it, it, "https://a.example/$it.mp4", ExtractorLinkType.VIDEO) }
        fun saved() = LinkCache.get("Api", "stopped")?.let { c -> c.links.map { it.name } to c.complete }

        LinkCache.put("Api", "stopped", links("a"), emptyList(), null, complete = false)
        LinkCache.put("Api", "stopped", links("a", "b"), emptyList(), null, complete = false)
        assertEquals(listOf("a", "b") to false, saved())
        LinkCache.put("Api", "stopped", links("a", "b", "c"), emptyList(), null)
        assertEquals(listOf("a", "b", "c") to true, saved())
        // Searching again, just started: closing the app now keeps the whole list
        LinkCache.put("Api", "stopped", links("d"), emptyList(), null, complete = false)
        assertEquals(listOf("a", "b", "c") to true, saved())
        LinkCache.put("Api", "stopped", links("d"), emptyList(), null)
        assertEquals(listOf("d") to true, saved())
    }

    @Test
    fun theOldFileMovesIntoTheDatabase() {
        val dir = Files.createTempDirectory("cs-sources").toFile()
        val json = java.io.File(dir, "link-cache.json")
        fun entry(savedAt: Long, name: String) = CachedLinks(savedAt, listOf(CachedLink("S", name, "https://a.example/$name", "", 1080, emptyMap(), ExtractorLinkType.VIDEO)), emptyList(), "https://a.example/$name")
        val now = System.currentTimeMillis()
        // As version 1.2.17 wrote it, without "complete"
        json.writeText(jsonMapper.writeValueAsString(mapOf("new" to entry(now - 1000, "x"), "old" to entry(now - 2 * LinkCache.MAX_AGE_MS, "y"))).replace(",\"complete\":true", ""))

        val db = LinkCache.open(java.io.File(dir, "sources.db"))
        assertEquals("x", LinkCache.read(db, "new")!!.links.single().name)
        assertEquals("https://a.example/x", LinkCache.read(db, "new")!!.lastPlayedUrl)
        assertNull(LinkCache.read(db, "old"))
        assertEquals(false, json.exists())
        db.close()
        // Still there the next time the app starts
        LinkCache.open(java.io.File(dir, "sources.db")).let { assertEquals("x", LinkCache.read(it, "new")!!.links.single().name); it.close() }
    }
}
