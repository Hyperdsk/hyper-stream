package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream4.desktop.data.Bookmark
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryState
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.data.WatchType
import com.lagradost.cloudstream4.desktop.shows.ScheduledEpisode
import com.lagradost.cloudstream4.desktop.shows.ShowTracker
import com.lagradost.cloudstream4.desktop.shows.TrackedShow
import com.lagradost.cloudstream4.desktop.ui.dayLabel
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.LocalDate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.data.JsonFile
import com.lagradost.cloudstream4.desktop.data.jsonFile
import com.lagradost.cloudstream4.desktop.shows.NewEpisode
import com.lagradost.cloudstream4.desktop.ui.AppLayout
import com.lagradost.cloudstream4.desktop.ui.CalendarTab
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LibraryScreen
import com.lagradost.cloudstream4.desktop.ui.LocalAppLayout
import com.lagradost.cloudstream4.desktop.ui.LocalNavigator
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import org.jetbrains.skia.EncodedImageFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** New episodes of shows being watched, with a made-up extension. */
class ShowTrackerTest {
    private val day = 24 * 60 * 60 * 1000L

    private class ShowApi(override var name: String) : MainAPI() {
        override var mainUrl = "https://example.invalid"
        var episodes = 2
        /** Listed with a date in the future. */
        var announced: Long? = null
        override suspend fun load(url: String): LoadResponse {
            val list = (1..episodes).map { n -> newEpisode("ep$n", { season = 1; episode = n }, fix = false) } +
                listOfNotNull(announced?.let { at -> newEpisode("later", { season = 1; episode = episodes + 1; date = at }, fix = false) })
            return newTvSeriesLoadResponse("Tracked Zzqx Show", url, TvType.TvSeries, list)
        }
    }

    private fun watched(api: String, url: String, episode: Int, data: String = "ep$episode", at: Long = System.currentTimeMillis(), name: String = "Tracked Zzqx Show") =
        HistoryEntry(url, api, name, null, null, data, null, 1, episode, 100, 100, at)

    @Test
    fun aNewEpisodeIsFoundToldOnceAndOfferedInUpNext() = runBlocking {
        LibraryStore.clearHistory()
        val api = ShowApi("Tracked")
        APIHolder.allProviders.add(api)
        SettingsStore.update { it.copy(newEpisodeAlerts = true) }
        val told = mutableListOf<String>()
        ShowTracker.notifier = ShowTracker.Notifier { title, text, _, _ -> told += "$title: $text" }
        LibraryStore.saveProgress(watched("Tracked", "https://example.invalid/s", 2))
        ShowTracker.check(force = true)
        assertEquals(emptyList(), told, "the first look only learns what there is")
        assertEquals(emptyList(), LibraryStore.state.value.continueWatching, "nothing after the last one")
        // Announced isn't out
        api.announced = System.currentTimeMillis() + 3 * day
        ShowTracker.check(force = true)
        assertEquals(emptyList(), told)
        val library = LibraryStore.state.value
        assertEquals(emptyList(), library.continueWatching, "an announced episode can't be next yet")
        api.announced = null
        api.episodes = 3
        ShowTracker.check(force = true)
        assertEquals(listOf("Tracked Zzqx Show: Season 1 episode 3 is out"), told)
        assertEquals(listOf(3), ShowTracker.newEpisodes(LibraryStore.state.value, ShowTracker.state.value).map { it.second.episode })
        assertEquals(listOf("ep3"), LibraryStore.state.value.continueWatching.map { it.episodeData })
        ShowTracker.check(force = true)
        assertEquals(1, told.size, "told once")
        // Watched: not new any more
        LibraryStore.saveProgress(watched("Tracked", "https://example.invalid/s", 3))
        assertEquals(emptyList(), ShowTracker.newEpisodes(LibraryStore.state.value, ShowTracker.state.value))
    }

    @Test
    fun renumberedSitesAreNotNewEpisodes() {
        val api = ShowApi("X")
        val old = TrackedShow("X", "u", "Show", null, known = setOf("1:1", "1:2"), checkedAt = 1)
        fun episodes(range: IntRange, s: Int) = range.map { n -> api.newEpisode("d$s-$n") { season = s; episode = n } as Episode }
        assertEquals(listOf(3), ShowTracker.newIn(old, episodes(1..3, 1), 10).map { it.episode })
        assertEquals(0, ShowTracker.newIn(old, episodes(1..3, 2), 10).size, "none of the old ones there")
        assertEquals(0, ShowTracker.newIn(old, episodes(1..90, 1), 10).size, "a whole catalogue")
        assertEquals(0, ShowTracker.newIn(old, episodes(1..2, 1) + episodes(1..1, 0), 10).size, "a special")
    }

    @Test
    fun followsShowsBeingWatchedOnce() {
        val now = System.currentTimeMillis()
        fun mark(name: String, type: WatchType, kind: TvType = TvType.TvSeries) = Bookmark("u-$name", "B", name, null, null, kind.name, type)
        val library = LibraryState(
            bookmarks = listOf(mark("Severance", WatchType.WATCHING), mark("Old One", WatchType.COMPLETED), mark("A Film", WatchType.WATCHING, TvType.Movie), mark("Boring", WatchType.DROPPED), mark("Later", WatchType.PLANTOWATCH)).toPersistentList(),
            history = listOf(
                watched("A", "1", 1, name = "Severance (2022)"), watched("A", "2", 1, name = "Boring"),
                watched("A", "3", 1, name = "Ages Ago", at = now - 200 * day), watched("A", "4", 1, name = "Fresh"),
            ).toPersistentList(),
        )
        assertEquals(setOf("Severance (2022)", "Fresh", "Old One"), ShowTracker.followed(library, now).map { it.name }.toSet())
    }

    @Test
    fun anEpisodeNumberedDifferentlyByImdbIsListedOnce() {
        val day = 24 * 60 * 60_000L
        val own = listOf(ScheduledEpisode(1, 13, "Final Declaration", 100 * day))
        val listed = listOf(ScheduledEpisode(2, 13, "Episode 13", 100 * day + 60_000), ScheduledEpisode(2, 14, "Episode 14", 107 * day))
        assertEquals(listOf(1 to 13, 2 to 14), ShowTracker.mergeSchedules(own, listed).map { it.season to it.episode })
        assertEquals(2, ShowTracker.mergeSchedules(emptyList(), listed).size)
    }

    @Test
    fun daysReadNaturally() {
        val today = LocalDate.of(2026, 12, 26)
        assertEquals("Today", dayLabel(today, today))
        assertEquals("Tomorrow", dayLabel(today.plusDays(1), today))
        assertEquals("Monday, December 28", dayLabel(today.plusDays(2), today))
        assertEquals("January 2, 2027", dayLabel(LocalDate.of(2027, 1, 2), today))
        assertTrue(ShowTracker.numbers(2, 5) == "Season 2 episode 5")
    }

    /** With CS_RENDER_DIR set, saves pictures of the Library's two pages. */
    @Test
    fun rendersNewEpisodesAndCalendar() {
        val dir = System.getenv("CS_RENDER_DIR")?.let(::File) ?: return
        val now = System.currentTimeMillis()
        val shows = listOf("Severance" to 2, "The Bear" to 4, "Silo" to 3)
        shows.forEach { (name, s) -> LibraryStore.saveProgress(HistoryEntry("https://example.invalid/$name", "Render", name, null, null, "$name-1", null, s, 1, 100, 100, now)) }
        // The app may still be saving the same file for the test before this one
        JsonFile.flushAll()
        jsonFile<List<TrackedShow>>("shows.json") { emptyList() }.write(shows.mapIndexed { i, (name, s) ->
            TrackedShow("Render", "https://example.invalid/$name", name, null, null, setOf("$s:1"), now,
                new = if (i < 2) listOf(NewEpisode("$name-n", if (i == 0) "Hello, Ms. Cobel" else null, s, 2, now - i * day)) else emptyList(),
                schedule = listOf(ScheduledEpisode(s, 3, "The Next One", now + i * day), ScheduledEpisode(s, 4, null, now + (7 + i) * day)))
        })
        dir.mkdirs()
        for ((page, tab) in listOf("new" to -1, "calendar" to 1)) {
            val scene = ImageComposeScene(1200, 760, Density(1f)) {
                HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                    CompositionLocalProvider(LocalNavigator provides Navigator(), LocalAppLayout provides AppLayout.forWidth(1200.dp)) {
                        Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { if (tab < 0) LibraryScreen() else CalendarTab() }
                    }
                }
            }
            repeat(4) { scene.render(it * 300_000_000L) }
            File(dir, "library-$page.png").writeBytes(scene.render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            scene.close()
        }
    }
}
