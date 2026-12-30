package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.TrailerData
import com.lagradost.cloudstream3.newAudioFile
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.player.MpvPlayer
import com.lagradost.cloudstream4.desktop.player.Trailers
import com.lagradost.cloudstream4.desktop.player.separateAudio
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.PlayerModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume

class TrailerTest {
    @Test
    fun picksAPictureEveryDevicePlaysAndTheOriginalSound() = runBlocking {
        suspend fun link(name: String, q: Int, vararg sound: String) = newExtractorLink("YouTube", name, "https://v/$name$q") {
            quality = q
            audioTracks = sound.map { newAudioFile(it) }
        }
        val sound = arrayOf("https://a/?itag=251&xtags=acont%3Ddubbed%3Alang%3Dde", "https://a/?itag=249", "https://a/?itag=140&xtags=acont%3Doriginal", "https://a/?itag=251")
        val order = Trailers.order(listOf(link("YouTube VP9", 2160), link("YouTube VP9", 1080), link("YouTube H264", 1080), link("YouTube H264", 720)))
        assertEquals(listOf("YouTube H264" to 720, "YouTube H264" to 1080, "YouTube VP9" to 1080, "YouTube VP9" to 2160), order.map { it.name to it.quality })
        assertEquals("https://a/?itag=140&xtags=acont%3Doriginal", link("x", 1080, *sound).separateAudio()?.url)
        assertEquals(null, link("x", 1080).separateAudio())
    }
}

/** A YouTube trailer in the real player. Only with CS_ONLINE set, as it needs the network. */
class TrailerOnlineTest {
    @Test
    fun aYoutubeTrailerPlaysWithSoundAndLeavesNoTrace() = runBlocking {
        Assume.assumeTrue(System.getenv("CS_ONLINE") != null)
        LibrarySetup.init()
        val player = assertNotNull(MpvPlayer.create())
        player.toggleMute()
        val trailer = TrailerData("https://www.youtube.com/watch?v=aqz-KE-bpKQ", null, false)
        val model = PlayerModel(PlayRequest("Site", "https://site/film", "Film", null, null, listOf(PlayableEpisode("trailer", "Trailer", null, null)), 0, trailers = listOf(trailer)), player)
        try {
            val s = withTimeout(60_000) { player.state.first { it.timeMs > 4_000 && it.audioTracks.any { t -> t.id >= 0 } } }
            println("PLAYS length=${s.lengthMs} audio=${s.audioTracks} source=${model.state.value.links[model.state.value.current!!].let { it.name + it.quality }}")
            assertTrue(s.lengthMs > 60_000)
        } finally {
            model.dispose()
            player.release()
        }
        assertTrue(LibraryStore.state.value.history.isEmpty())
    }

    /** As an extension's source: opened right after it was found, and again from the saved list. CS_ONLINE can be a video's id. */
    @Test
    fun aYoutubeSourcePlaysWithSoundAtOnceAndFromTheSavedList() = runBlocking {
        val id = System.getenv("CS_ONLINE")
        Assume.assumeTrue(id != null)
        LibrarySetup.init()
        var searches = 0
        APIHolder.allProviders.add(object : MainAPI() {
            override var name = "Tube"
            override var mainUrl = "https://example.invalid"
            override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
                searches++
                return loadExtractor(data, null, subtitleCallback, callback)
            }
        })
        val video = "https://www.youtube.com/watch?v=" + id.takeIf { it.length == 11 }.orEmpty().ifEmpty { "aqz-KE-bpKQ" }
        repeat(2) { round ->
            val player = assertNotNull(MpvPlayer.create())
            player.toggleMute()
            val model = PlayerModel(PlayRequest("Tube", "https://example.invalid/t", "T", null, null, listOf(PlayableEpisode(video, "E", null, null)), 0), player)
            try {
                val s = withTimeout(60_000) { player.state.first { it.timeMs > 4_000 && it.audioTracks.any { t -> t.id >= 0 } } }
                val ui = model.state.value
                println("PLAYS round=$round length=${s.lengthMs} audio=${s.audioTracks.size} source=${ui.links[ui.current!!].let { it.name + " " + it.quality }} failed=${ui.failed.size} searches=$searches")
                assertTrue(ui.failed.isEmpty())
            } finally {
                model.dispose()
                player.release()
            }
        }
        assertEquals(1, searches)
    }
}
