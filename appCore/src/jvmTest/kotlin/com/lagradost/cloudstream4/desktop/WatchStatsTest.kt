package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryData
import com.lagradost.cloudstream4.desktop.data.StatsPeriod
import com.lagradost.cloudstream4.desktop.data.WatchLog
import com.lagradost.cloudstream4.desktop.data.WatchStats
import com.lagradost.cloudstream4.desktop.data.WatchedDay
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WatchStatsTest {
    private val today = LocalDate.of(2026, 12, 31)
    private val hour = 3_600_000L
    private fun day(ago: Long, title: String, ms: Long, show: Boolean = false, finished: Int = 0, vararg genres: String) =
        WatchedDay(today.minusDays(ago).toString(), title, show, ms, finished, genres.toList())

    @Test
    fun countsWhatFallsInThePeriod() {
        val days = listOf(day(400, "Old", hour), day(20, "Dune", 2 * hour, finished = 1), day(1, "Lost", hour, show = true, finished = 2, "Drama"), day(0, "Lost", hour, show = true, finished = 1, "Drama", "Mystery"))
        val week = WatchStats.of(days, StatsPeriod.Week, today)
        assertEquals(2 * hour, week.totalMs)
        assertEquals(0 to 3, week.films to week.episodes)
        assertEquals(listOf(0L, 0, 0, 0, 0, hour, hour), week.bars.map { it.ms })
        assertEquals("Thu", week.bars.last().label)
        assertEquals(2, week.streak)
        assertEquals(listOf("Lost" to 2 * hour), week.titles)
        assertEquals(listOf("Drama" to 2 * hour, "Mystery" to hour), week.genres)
        val month = WatchStats.of(days, StatsPeriod.Month, today)
        assertEquals(30, month.bars.size)
        assertEquals(1 to 4 * hour, month.films to month.totalMs)
        assertEquals(12, WatchStats.of(days, StatsPeriod.Year, today).bars.size)
        val all = WatchStats.of(days, StatsPeriod.All, today)
        assertEquals(listOf("2025" to hour, "2026" to 4 * hour), all.bars.map { it.label to it.ms })
        // Each period's bars add up to its total
        StatsPeriod.entries.forEach { p -> WatchStats.of(days, p, today).let { s -> assertEquals(s.totalMs, s.bars.sumOf { it.ms }, p.label) } }
        assertEquals(listOf("0 min", "under a minute", "45 min", "2 h", "2 h 5 min"), listOf(0, 20_000, 45 * 60_000, 2 * hour, 2 * hour + 300_000).map { WatchStats.time(it.toLong()) })
    }

    @Test
    fun startsFromTheHistoryAndGoesOnFromThere() {
        fun entry(data: String, position: Long, length: Long, episode: Int? = null) = HistoryEntry(
            "u", "A", "Lost", null, null, data, null, episode?.let { 1 }, episode, position, length, updatedAt = today.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli(),
        )
        val seeded = WatchLog.fromHistory(listOf(entry("1", hour, hour, 1), entry("2", hour / 2, hour, 2), entry("marked", 1, 1, 3), entry("wrong", 90_000_000, 90_000_000, 4)), ZoneOffset.UTC)
        assertEquals(listOf(WatchedDay("2026-12-31", "Lost", true, hour * 3 / 2, 1)), seeded)

        val folder = "test-stats-${UUID.randomUUID()}/"
        val library = LibraryData(folder)
        repeat(3) { library.log.add("Dune (2021)", false, listOf("Sci-Fi"), 5_000, day = today) }
        // The same film as another extension calls it, and its end
        library.log.add("Dune", false, emptyList(), 0, finished = 1, day = today)
        val only = library.log.state.value.days.single()
        assertEquals(Triple(15_000L, 1, listOf("Sci-Fi")), Triple(only.ms, only.finished, only.genres))
        com.lagradost.cloudstream4.desktop.data.JsonFile.flushAll()
        assertEquals(library.log.state.value, LibraryData(folder).log.state.value, "still there after a restart")
        library.clearHistory()
        assertTrue(LibraryData(folder).log.state.value.days.isEmpty())
    }

    @Test
    fun devicesAddUpAndTheHistoryCountsOnce() {
        val log = LibraryData("test-stats-${UUID.randomUUID()}/").log
        log.add("Lost", true, listOf("Drama"), hour, finished = 1, day = today)
        val own = log.forSync().entries.single()
        assertEquals("${WatchLog.device}|$today", own.key)

        // The same show on the same day, on a TV that began to count two days before
        log.applyRemote("tv|$today", listOf(day(0, "Lost", 2 * hour, show = true, finished = 2)))
        log.applyRemote("tv|${today.minusDays(2)}", listOf(day(2, "Dune", hour)))
        // Worked out from the history all devices have: the TV counted yesterday's and today's itself
        for (ago in listOf(0L, 1L, 5L)) log.applyRemote("history|${today.minusDays(ago)}", listOf(day(ago, "Old", hour)))
        val stats = WatchStats.of(log.state.value.all, StatsPeriod.Week, today)
        assertEquals(5 * hour, stats.totalMs)
        assertEquals(3 to 3, stats.episodes to stats.daysWatched)
        assertEquals("Lost" to 3 * hour, stats.titles.first())

        // The TV's newer count replaces its older one, and leaves this device's
        log.applyRemote("tv|$today", listOf(day(0, "Lost", 3 * hour, show = true, finished = 3)))
        assertEquals(6 * hour, WatchStats.of(log.state.value.all, StatsPeriod.Week, today).totalMs)
        log.applyRemote("tv|$today", null)
        assertEquals(listOf(own.value), log.forSync().filterKeys { it.endsWith("$today") && !it.startsWith("history") }.values.toList())
    }

    @Test
    fun aBackupOfAnotherDeviceIsStillThatDevicesCount() {
        val folder = "test-stats-${UUID.randomUUID()}/"
        LibraryData(folder).log.add("Dune", false, emptyList(), hour, day = today)
        com.lagradost.cloudstream4.desktop.data.JsonFile.flushAll()
        val file = java.io.File(com.lagradost.cloudstream4.desktop.data.AppDirs.data, folder + "watch-log.json")
        file.writeText(file.readText().replace("\"${WatchLog.device}\"", "\"oldphone\""))
        val log = LibraryData(folder).log
        assertEquals(setOf("oldphone|$today"), log.forSync().keys)
        log.add("Dune", false, emptyList(), hour, day = today)
        assertEquals(setOf("oldphone|$today", "${WatchLog.device}|$today"), log.forSync().keys)
        assertEquals(2 * hour, log.state.value.all.sumOf { it.ms })
    }
}
