package com.lagradost.cloudstream4.desktop.data

import com.fasterxml.jackson.annotation.JsonProperty
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** How long one title was watched on one day. */
data class WatchedDay(
    /** 2026-12-31 */
    @JsonProperty("day") val day: String,
    @JsonProperty("title") val title: String,
    @JsonProperty("show") val show: Boolean,
    @JsonProperty("ms") val ms: Long,
    /** Films or episodes watched to their end. */
    @JsonProperty("finished") val finished: Int = 0,
    @JsonProperty("genres") val genres: List<String> = emptyList(),
)

data class WatchLogData(
    @JsonProperty("days") val days: List<WatchedDay> = emptyList(),
    /** The first day time was counted. What's before it is worked out from the history. Null until then. */
    @JsonProperty("since") val since: String? = null,
)

/** The time one profile spent watching, for its stats. It never leaves this device. */
class WatchLog(folder: String, history: List<HistoryEntry>) {
    private val file = jsonFile<WatchLogData>(folder + "watch-log.json") { WatchLogData() }
    private val _state = MutableStateFlow(file.read().let { if (it.since != null) it else WatchLogData(fromHistory(history)) })
    val state: StateFlow<WatchLogData> = _state.asStateFlow()

    /** [ms] more of a title, or another film or episode of it [finished]. */
    @Synchronized
    fun add(title: String, show: Boolean, genres: List<String>, ms: Long, finished: Int = 0, day: LocalDate = LocalDate.now()) {
        val key = titleKey(title, show)
        val today = day.toString()
        val days = _state.value.days
        val i = days.indexOfLast { it.day == today && it.show == show && titleKey(it.title, it.show) == key }
        val next = if (i < 0) days + WatchedDay(today, title, show, ms, finished, genres.take(5))
        else days.toMutableList().also { it[i] = it[i].copy(ms = it[i].ms + ms, finished = it[i].finished + finished, genres = it[i].genres.ifEmpty { genres.take(5) }) }
        _state.value = WatchLogData(next.takeLast(MAX), _state.value.since ?: today)
        file.writeSoon { _state.value }
    }

    @Synchronized
    fun clear() {
        _state.value = WatchLogData(since = LocalDate.now().toString())
        file.write(_state.value)
    }

    companion object {
        /** Years of watching several titles every day. */
        private const val MAX = 10_000

        /** Each film or episode counts as watched once, on the day it was last played. */
        internal fun fromHistory(history: List<HistoryEntry>, zone: ZoneId = ZoneId.systemDefault()): List<WatchedDay> =
            // Marked as watched, without playing it, has a length of 1; a day or more is a mistake (see resumeMs)
            history.filter { it.durationMs in 60_000 until 86_400_000 && it.positionMs > 0 }
                .groupBy { Triple(Instant.ofEpochMilli(it.updatedAt).atZone(zone).toLocalDate(), it.titleKey, it.season != null || it.episode != null) }
                .map { (key, played) ->
                    WatchedDay(key.first.toString(), played.first().name, key.third, played.sumOf { it.positionMs.coerceAtMost(it.durationMs) }, played.count { it.finished })
                }.sortedBy { it.day }
    }
}

enum class StatsPeriod(val label: String) { Week("7 days"), Month("30 days"), Year("This year"), All("All time") }

/** One bar: a day, month or year. */
data class StatsBar(val label: String, val name: String, val ms: Long)

/** What the stats page shows for one period. */
data class WatchStats(
    val totalMs: Long,
    val films: Int,
    val episodes: Int,
    val daysWatched: Int,
    /** Days in a row up to today, or yesterday when nothing was watched yet today. */
    val streak: Int,
    val bars: List<StatsBar>,
    val titles: List<Pair<String, Long>>,
    val genres: List<Pair<String, Long>>,
) {
    companion object {
        fun of(days: List<WatchedDay>, period: StatsPeriod, today: LocalDate = LocalDate.now()): WatchStats {
            val dated = days.mapNotNull { d -> runCatching { LocalDate.parse(d.day) }.getOrNull()?.let { it to d } }.filter { it.first <= today }
            val from = when (period) {
                StatsPeriod.Week -> today.minusDays(6)
                StatsPeriod.Month -> today.minusDays(29)
                StatsPeriod.Year -> today.withDayOfYear(1)
                StatsPeriod.All -> LocalDate.MIN
            }
            val shown = dated.filter { it.first >= from }
            fun total(on: (LocalDate) -> Boolean) = shown.filter { on(it.first) }.sumOf { it.second.ms }
            fun word(value: Enum<*>) = value.name.lowercase().replaceFirstChar { it.uppercase() }.take(3)
            fun month(m: java.time.Month) = word(m)
            val bars = when (period) {
                StatsPeriod.Week -> (0..6L).map { from.plusDays(it) }.map { d -> StatsBar(word(d.dayOfWeek), "${word(d.dayOfWeek)} ${d.dayOfMonth} ${month(d.month)}", total { it == d }) }
                StatsPeriod.Month -> (0..29L).map { from.plusDays(it) }.mapIndexed { i, d -> StatsBar(if (i % 7 == 1) "${d.dayOfMonth} ${month(d.month)}" else "", "${d.dayOfMonth} ${month(d.month)}", total { it == d }) }
                StatsPeriod.Year -> java.time.Month.entries.map { m -> StatsBar(month(m), "${month(m)} ${today.year}", total { it.month == m }) }
                StatsPeriod.All -> ((shown.minOfOrNull { it.first.year } ?: today.year)..today.year).map { y -> StatsBar("$y", "$y", total { it.year == y }) }
            }
            val watched = dated.map { it.first }.toSet()
            var streak = 0
            var day = if (today in watched) today else today.minusDays(1)
            while (day in watched) { streak++; day = day.minusDays(1) }
            return WatchStats(
                totalMs = shown.sumOf { it.second.ms },
                films = shown.filter { !it.second.show }.sumOf { it.second.finished },
                episodes = shown.filter { it.second.show }.sumOf { it.second.finished },
                daysWatched = shown.map { it.first }.distinct().size,
                streak = streak,
                bars = bars,
                titles = shown.groupBy { titleKey(it.second.title, it.second.show) }.values.map { same -> same.last().second.title to same.sumOf { it.second.ms } }.sortedByDescending { it.second }.take(5),
                genres = shown.flatMap { (_, d) -> d.genres.map { it to d.ms } }.groupBy({ it.first }, { it.second }).map { (g, ms) -> g to ms.sum() }.sortedByDescending { it.second }.take(5),
            )
        }

        /** "3 h 20 min", "45 min", "under a minute". */
        fun time(ms: Long): String {
            val minutes = ms / 60_000
            return when {
                minutes == 0L -> if (ms > 0) "under a minute" else "0 min"
                minutes < 60 -> "$minutes min"
                minutes % 60 == 0L -> "${minutes / 60} h"
                else -> "${minutes / 60} h ${minutes % 60} min"
            }
        }
    }
}
