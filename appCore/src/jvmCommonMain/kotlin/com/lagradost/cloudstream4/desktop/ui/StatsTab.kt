package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.StatsBar
import com.lagradost.cloudstream4.desktop.data.StatsPeriod
import com.lagradost.cloudstream4.desktop.data.WatchStats
import com.lagradost.cloudstream4.desktop.sync.SyncManager

/** How much was watched, when and what. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatsTab() {
    val log by LibraryStore.watched.collectAsState()
    var period by rememberSaveable { mutableStateOf(StatsPeriod.Week) }
    val signedIn = SyncManager.ui.collectAsState().value.signedIn
    val days = remember(log) { log.all }
    val stats = remember(days, period) { WatchStats.of(days, period) }
    val where = if (signedIn) "Your stats are saved in your account, and count what you watch on all your devices."
    else "Your stats stay on this device. Sign in under Settings, Sync to count what you watch on all your devices."
    if (days.isEmpty()) return MessageBox("Nothing to count yet", "Watch something, and how much and what you watched shows up here. $where")
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = appLayout.gutter, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatsPeriod.entries.forEach { p -> FilterChip(selected = p == period, onClick = { period = p }, label = { Text(p.label) }) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Figure(WatchStats.time(stats.totalMs), "watched")
            Figure("${stats.films}", if (stats.films == 1) "film finished" else "films finished")
            Figure("${stats.episodes}", if (stats.episodes == 1) "episode finished" else "episodes finished")
            Figure("${stats.daysWatched}", if (stats.daysWatched == 1) "day with something on" else "days with something on")
            if (stats.streak > 1) Figure("${stats.streak}", "days in a row")
        }
        if (stats.totalMs > 0) {
            Bars(stats.bars, period)
            Ranking("Most watched", stats.titles)
            if (stats.genres.isNotEmpty()) Ranking("Genres", stats.genres)
        } else Text("Nothing was watched in this time.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            where + if (log.estimated.isNotEmpty()) " Time from before counting began is worked out from your watch history, so it can be a little off." else "",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Figure(value: String, label: String) = Column {
    Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One bar for each day, month or year. The line above says how much the chosen one is: at first the longest. */
@Composable
private fun Bars(bars: List<StatsBar>, period: StatsPeriod) {
    val most = bars.maxOf { it.ms }
    var chosen by remember(period) { mutableStateOf<Int?>(null) }
    val shown = chosen?.takeIf { it in bars.indices } ?: bars.indexOfFirst { it.ms == most }
    Column(Modifier.fillMaxWidth()) {
        Text("${bars[shown].name}: ${WatchStats.time(bars[shown].ms)}", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth().padding(top = 10.dp).height(140.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            bars.forEachIndexed { i, bar ->
                val interaction = remember { MutableInteractionSource() }
                val over by interaction.collectIsHighlightedAsState()
                LaunchedEffect(over) { if (over) chosen = i }
                // All of the column can be pointed at, not only the bar
                Box(
                    Modifier.weight(1f).fillMaxHeight().hoverable(interaction)
                        .selectable(selected = i == shown, interactionSource = interaction, indication = tvIndication) { chosen = i }
                        .semantics { contentDescription = "${bar.name}: ${WatchStats.time(bar.ms)}" },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    if (bar.ms > 0) Box(
                        Modifier.widthIn(max = 40.dp).fillMaxWidth(0.8f).fillMaxHeight((bar.ms.toFloat() / most).coerceAtLeast(0.02f))
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = if (i == shown) 1f else 0.6f)),
                    )
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            // A month's labels are wider than its bars: one for each week, over the days after it
            if (period == StatsPeriod.Month) {
                Spacer(Modifier.weight(1f))
                bars.drop(1).chunked(7).forEach { week -> AxisLabel(week.first().label, Modifier.weight(week.size.toFloat())) }
            }
            else bars.forEach { Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { AxisLabel(if (bars.size > 7 && appLayout.compact) it.label.take(1) else it.label) } }
        }
    }
}

@Composable
private fun AxisLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)

@Composable
private fun Ranking(title: String, rows: List<Pair<String, Long>>) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    rows.forEach { (name, ms) ->
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth()) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(WatchStats.time(ms), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(
                Modifier.padding(top = 4.dp).fillMaxWidth((ms.toFloat() / rows.first().second).coerceIn(0.01f, 1f)).height(6.dp)
                    .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)).background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}
