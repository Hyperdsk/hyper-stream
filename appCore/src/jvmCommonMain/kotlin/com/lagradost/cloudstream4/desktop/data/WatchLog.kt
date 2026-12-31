package com.lagradost.cloudstream4.desktop.data

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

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
    /** When this last changed, for sync. */
    @JsonProperty("at") val at: Long = 0,
)

data class WatchLogData(
    /** Counted on this device. */
    @JsonProperty("days") val days: List<WatchedDay> = emptyList(),
    /** Which one that is: a copy restored on another device is still this one's count, not the new one's. */
    @JsonProperty("device") val device: String? = null,
    /** The first day time was counted here. Null until then. */
    @JsonProperty("since") val since: String? = null,
    /**
     * Counted on the account's other devices, by device. Each keeps its own count, or the same day on
     * two of them would leave only the later one's. [HISTORY] is what's worked out from the watch
     * history for the time before: the history is the same on all of them, so they share that one.
     */
    @JsonProperty("devices") val devices: Map<String, List<WatchedDay>> = emptyMap(),
    /** [HISTORY] is settled, and isn't worked out again from a history that other devices added to. */
    @JsonProperty("settled") val settled: Boolean = false,
) {
    private val counted get() = days + devices.filterKeys { it != HISTORY }.values.flatten()

    /** Worked out from the history: only for the days before any device counted. */
    @get:JsonIgnore
    val estimated: List<WatchedDay>
        get() {
            val first = counted.minOfOrNull { it.day }
            return devices[HISTORY].orEmpty().filter { first == null || it.day < first }
        }

    /** All of it, from every device. */
    @get:JsonIgnore
    val all: List<WatchedDay> get() = (estimated + counted).sortedBy { it.day }

    companion object {
        const val HISTORY = "history"
    }
}

/** The time one profile spent watching, for its stats. It syncs with the account, when signed in. */
class WatchLog(folder: String, history: List<HistoryEntry>) {
    private val file = jsonFile<WatchLogData>(folder + "watch-log.json") { WatchLogData() }
    private val _state = MutableStateFlow(start(file.read(), history))
    val state: StateFlow<WatchLogData> = _state.asStateFlow()

    private fun start(file: WatchLogData, history: List<HistoryEntry>): WatchLogData {
        val saved = if (file.device == null || file.device == device) file.copy(device = device)
        else file.copy(days = emptyList(), device = device, devices = file.devices + (file.device to file.days))
        if (saved.since == null) return if (saved.settled) saved else saved.copy(devices = saved.devices + (WatchLogData.HISTORY to fromHistory(history)))
        // Saved together at first
        val (early, counted) = saved.days.partition { it.day < saved.since }
        return if (early.isEmpty()) saved else saved.copy(days = counted, devices = saved.devices + (WatchLogData.HISTORY to early))
    }

    /** [ms] more of a title, or another film or episode of it [finished]. */
    @Synchronized
    fun add(title: String, show: Boolean, genres: List<String>, ms: Long, finished: Int = 0, day: LocalDate = LocalDate.now()) {
        val key = titleKey(title, show)
        val today = day.toString()
        val days = _state.value.days
        val now = System.currentTimeMillis()
        val i = days.indexOfLast { it.day == today && it.show == show && titleKey(it.title, it.show) == key }
        val next = if (i < 0) days + WatchedDay(today, title, show, ms, finished, genres.take(5), now)
        else days.toMutableList().also {
            it[i] = it[i].copy(ms = it[i].ms + ms, finished = it[i].finished + finished, genres = it[i].genres.ifEmpty { genres.take(5) }, at = maxOf(now, it[i].at + 1))
        }
        _state.value = _state.value.let { it.copy(days = next.takeLast(MAX), since = it.since ?: today) }
        file.writeSoon { _state.value }
    }

    /** Forgets everything, also what other devices counted: once synced, they forget it too. */
    @Synchronized
    fun clear() {
        _state.value = WatchLogData(device = device, since = LocalDate.now().toString())
        file.write(_state.value)
    }

    // ---------- Other devices (sync) ----------

    /** What each device watched on each day, by "device|day". */
    @Synchronized
    fun forSync(): Map<String, List<WatchedDay>> {
        if (!_state.value.settled) {
            _state.value = _state.value.copy(settled = true)
            file.writeSoon { _state.value }
        }
        val s = _state.value
        return (s.devices + (device to s.days)).flatMap { (id, days) -> days.groupBy { "$id|${it.day}" }.entries }.associate { it.key to it.value }
    }

    /** What a device watched on a day, or its removal when [watched] is null. */
    @Synchronized
    fun applyRemote(key: String, watched: List<WatchedDay>?) {
        val id = key.substringBefore('|')
        val day = key.substringAfter('|')
        fun List<WatchedDay>.changed() = (filter { it.day != day } + watched.orEmpty()).sortedBy { it.day }
        val s = _state.value
        _state.value = if (id == device) s.copy(days = s.days.changed(), since = if (watched == null) s.since else minOf(s.since ?: day, day))
        else {
            val rest = s.devices[id].orEmpty().changed()
            s.copy(devices = if (rest.isEmpty()) s.devices - id else s.devices + (id to rest))
        }
        file.writeSoon { _state.value }
    }

    companion object {
        /** This installation. Not in Android's backups: a new phone restored from one would share the old one's count. */
        internal val device: String by lazy {
            val saved = jsonFile<Map<String, String>>("device.json") { emptyMap() }
            saved.read()["id"] ?: UUID.randomUUID().toString().take(8).also { saved.write(mapOf("id" to it)) }
        }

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
