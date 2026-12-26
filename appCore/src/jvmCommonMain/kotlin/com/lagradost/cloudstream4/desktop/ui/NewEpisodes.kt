package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.shows.NewEpisode
import com.lagradost.cloudstream4.desktop.shows.ShowTracker
import com.lagradost.cloudstream4.desktop.shows.TrackedShow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** How many new episodes haven't been looked at, for a number on Library's tab. */
@Composable
fun rememberUnseenEpisodes(): Int {
    val library by LibraryStore.state.collectAsState()
    val shows by ShowTracker.state.collectAsState()
    return remember(library, shows) { if (shows.values.none { s -> s.new.any { !it.seen } }) 0 else ShowTracker.newEpisodes(library, shows).count { !it.second.seen } }
}

/** "Today", "Tomorrow", "Friday, January 2". */
internal fun dayLabel(day: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(today, day)) {
    0L -> "Today"
    1L -> "Tomorrow"
    -1L -> "Yesterday"
    else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "EEEE, MMMM d" else "MMMM d, yyyy", Locale.ENGLISH))
}

private fun dayOf(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

@Composable
internal fun NewEpisodesTab() {
    val nav = LocalNavigator.current
    val library by LibraryStore.state.collectAsState()
    val shows by ShowTracker.state.collectAsState()
    val checking by ShowTracker.checking.collectAsState()
    val new = remember(library, shows) { ShowTracker.newEpisodes(library, shows) }
    LaunchedEffect(new.size) { ShowTracker.markSeen() }
    val today = LocalDate.now()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = appLayout.gutter, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "check") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (new.isEmpty()) "Nothing new right now. Shows you're watching are checked every few hours." else "New in the shows you're watching",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false),
                )
                TextButton(onClick = ShowTracker::checkNow, enabled = !checking) { Text(named(if (checking) "Checking…" else "Check now")) }
            }
        }
        items(new, key = { (show, e) -> "${show.key}|${e.data}" }) { (show, episode) ->
            ShowRow(
                show, episode.season, episode.episode, episode.name, "Found: ${dayLabel(dayOf(episode.foundAt), today)}",
                onOpen = { nav.open(Route.Details(show.apiName, show.url, show.name)) },
                onPlay = { nav.open(Route.Player(playRequest(show, episode))) },
            )
        }
    }
}

private fun playRequest(show: TrackedShow, episode: NewEpisode) = PlayRequest(
    apiName = show.apiName, parentUrl = show.url, title = show.name, posterUrl = show.posterUrl, posterHeaders = show.posterHeaders,
    episodes = listOf(PlayableEpisode(episode.data, episode.name, episode.season, episode.episode)), index = 0,
    startMs = LibraryStore.state.value.progress(show.apiName, episode.data)?.resumeMs ?: 0,
)

@Composable
internal fun CalendarTab() {
    val nav = LocalNavigator.current
    val library by LibraryStore.state.collectAsState()
    val shows by ShowTracker.state.collectAsState()
    val today = LocalDate.now()
    val days = remember(library, shows, today) {
        ShowTracker.upcoming(library, shows, today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()).groupBy { dayOf(it.second.at) }.toList()
    }
    if (days.isEmpty()) {
        MessageBox("Nothing scheduled", "Release dates of the shows you're watching appear here once they're announced.")
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = appLayout.gutter, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        days.forEach { (day, episodes) ->
            item(key = "day-$day") {
                Text(dayLabel(day, today).let { if (phoneLook) it.lowercase() else it }, style = if (phoneLook) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium, fontWeight = if (phoneLook) null else FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            }
            items(episodes, key = { (show, e) -> "${show.key}|${e.season}|${e.episode}|${e.at}" }) { (show, e) ->
                ShowRow(show, e.season, e.episode, e.name, null, onOpen = { nav.open(Route.Details(show.apiName, show.url, show.name)) }, onPlay = null)
            }
        }
        item(key = "from") { Text("Dates come from the extension or IMDb's listing, and can change.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp)) }
    }
}

@Composable
private fun ShowRow(show: TrackedShow, season: Int?, episode: Int?, name: String?, note: String?, onOpen: () -> Unit, onPlay: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().widthIn(max = 900.dp).then(if (phoneLook) Modifier else Modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).clickable(indication = tvIndication, interactionSource = null, onClick = onOpen).padding(if (phoneLook) PaddingValues(vertical = 6.dp) else PaddingValues(10.dp)), verticalAlignment = Alignment.CenterVertically) {
            RemoteImage(show.posterUrl, show.posterHeaders, Modifier.width(if (phoneLook) 56.dp else 44.dp).height(if (phoneLook) 84.dp else 66.dp).clip(corners(6.dp)))
            Spacer(Modifier.width(14.dp))
            Column {
                Text(plainText(show.name), style = if (phoneLook) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall, fontWeight = if (phoneLook) null else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        when { season != null && episode != null -> "S$season E$episode"; episode != null -> "Episode $episode"; else -> null },
                        name?.takeUnless { it.equals("Episode $episode", ignoreCase = true) },
                    ).joinToString(" · ").ifEmpty { "New episode" },
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (onPlay != null) Box(Modifier.padding(start = if (phoneLook) 8.dp else 0.dp, end = if (phoneLook) 0.dp else 10.dp)) { GlassButton(Icons.Default.PlayArrow, "Play", text = if (phoneLook) null else "Play", onClick = onPlay) }
    }
}
