package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryData
import com.lagradost.cloudstream4.desktop.data.LibraryState
import com.lagradost.cloudstream4.desktop.data.NextEpisode
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import com.lagradost.cloudstream4.desktop.data.titleKey
import kotlinx.collections.immutable.toPersistentList
import java.nio.file.Files
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpNextTest {
    private var clock = 1_000L

    @BeforeTest
    fun folder() {
        if (System.getProperty("cloudstream.dataDir") == null) System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-next").toString())
    }

    private fun entry(api: String, name: String, episode: Int? = null, position: Long = 50, next: Int? = null, season: Int? = episode?.let { 1 }) = HistoryEntry(
        parentUrl = "$api/$name", apiName = api, name = name, posterUrl = null, episodeData = "$api/$name/$episode", episodeName = null,
        season = season, episode = episode, positionMs = position, durationMs = 100, updatedAt = clock++,
        next = next?.let { NextEpisode("$api/$name/$it", null, 1, it) },
    )

    private fun upNext(vararg entries: HistoryEntry) = LibraryState(history = entries.toList().toPersistentList()).continueWatching

    @Test
    fun aFinishedEpisodeGivesWayToTheNextOne() {
        val row = upNext(entry("A", "Panchayat", episode = 3, position = 97, next = 4))
        assertEquals(listOf(4), row.map { it.episode })
        assertEquals(0L, row.single().positionMs)
        assertEquals("A/Panchayat/4", row.single().episodeData)
    }

    @Test
    fun aFinishedFilmOrTheLastEpisodeLeavesTheRow() {
        assertTrue(upNext(entry("A", "Vibe", position = 100), entry("A", "Panchayat", episode = 8, position = 100)).isEmpty())
    }

    @Test
    fun theSameTitleFromThreeExtensionsIsOneCard() {
        val row = upNext(entry("A", "Vibe"), entry("B", "Vibe (2026)"), entry("C", "Vibe (2026) Hindi Dubbed 1080p"))
        assertEquals(listOf("C"), row.map { it.apiName })
    }

    @Test
    fun differentTitlesStayApart() {
        // Another year, a film whose name is a language, and a film and a show with one name
        val row = upNext(
            entry("A", "Don (1978)"), entry("B", "Don (2006)"), entry("A", "Hindi Medium"), entry("A", "Medium"),
            entry("A", "Fargo"), entry("B", "Fargo", episode = 1),
        )
        assertEquals(6, row.size)
        assertNotEquals(titleKey("Hindi Medium", false), titleKey("Medium", false))
        assertEquals(titleKey("Vibe", true), titleKey("Vibe Season 2 Hindi", true))
    }

    @Test
    fun removingATitleKeepsItsProgressAndDoesNotBringTheNextEpisode() {
        val library = LibraryData("t-remove/")
        library.saveProgress(entry("A", "Panchayat", episode = 3, position = 40, next = 4))
        library.saveProgress(entry("B", "Panchayat (2020)", episode = 3, position = 60, next = 4))
        library.removeFromContinueWatching("B", "B/Panchayat (2020)")
        assertTrue(library.state.value.continueWatching.isEmpty())
        assertEquals(40L, library.state.value.progress("A", "A/Panchayat/3")!!.positionMs)
        // Played again: it's back
        library.saveProgress(entry("A", "Panchayat", episode = 3, position = 45).copy(updatedAt = System.currentTimeMillis() + 5))
        assertEquals(1, library.state.value.continueWatching.size)
        assertEquals(4, library.state.value.progress("A", "A/Panchayat/3")!!.next!!.episode)
    }

    @Test
    fun markingEpisodesWatchedMovesUpNextOn() {
        val library = LibraryData("t-mark/")
        library.markWatched((1..5).map { entry("A", "Dark", episode = it, position = 0, next = it + 1) })
        assertEquals(6, library.state.value.continueWatching.single().episode)
        assertTrue(library.state.value.progress("A", "A/Dark/2")!!.finished)
        library.markUnwatched("A", listOf("A/Dark/5", "A/Dark/4"))
        assertEquals(4, library.state.value.continueWatching.single().episode)
        assertNull(library.state.value.progress("A", "A/Dark/4"))
    }

    @Test
    fun oldEntriesAreSavedUnchangedSoSyncDoesNotSendThemAgain() {
        val json = jsonMapper.writeValueAsString(entry("A", "Vibe"))
        assertFalse("next" in json || "dismissed" in json, json)
    }

    @Test
    fun progressFromAnotherExtensionIsFound() {
        val state = LibraryState(history = listOf(entry("A", "Dark (2017)", episode = 2)).toPersistentList())
        assertEquals("A", state.progressElsewhere("B", "Dark", 2017, 1, 2)?.apiName)
        assertNull(state.progressElsewhere("B", "Dark", 2005, 1, 2))
        assertNull(state.progressElsewhere("B", "Dark", null, 2, 2))
    }
}
