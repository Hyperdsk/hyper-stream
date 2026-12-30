package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.Platform
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.TextButton
import com.lagradost.cloudstream4.desktop.player.SubtitleFiles
import androidx.compose.runtime.collectAsState
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Star
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.player.PlaybackState

enum class PanelTab(val label: String) { Sources("Sources"), Subtitles("Subtitles"), Audio("Audio"), Together("Room") }

private val panelColor = Color(0xF0141414)
private val rowColor = Color(0xFF1E1E1E)
private val dim = Color.White.copy(alpha = 0.6f)
private val warning = Color(0xFFFFB74D)

/** Quality buckets for grouping and filtering, best first. */
private fun bucket(quality: Int): String = when {
    quality >= 2160 -> "4K"
    quality >= 1440 -> "1440p"
    quality >= 1080 -> "1080p"
    quality >= 720 -> "720p"
    quality >= 480 -> "480p"
    quality > 0 && quality != 400 -> "Low"
    else -> "Other"
}

private val bucketOrder = listOf("4K", "1440p", "1080p", "720p", "480p", "Low", "Other")

/**
 * Side panel for choosing a source, subtitle or audio track. Takes the right side of the player,
 * closes on Escape or Back (handled by the player) or a click on the video. A remote opens it on the
 * current choice and stays inside it until it closes.
 */
@Composable
fun BoxScope.PlayerPanel(
    tab: PanelTab,
    onTab: (PanelTab) -> Unit,
    ui: PlayerUiState,
    playback: PlaybackState,
    model: PlayerModel,
    onClose: () -> Unit,
    /** A source was chosen; also closes the panel. */
    onPicked: () -> Unit = onClose,
) {
    val together = LocalTogether.current
    val room by together.state.collectAsState()
    // The current source or track, and the list it is in
    val current = remember(tab) { FocusRequester() }
    val list = remember(tab) { FocusRequester() }
    // Clicking the video area outside the panel closes it
    Box(
        // Not a stop for the remote: only a tap or click outside the panel closes it
        Modifier.fillMaxSize().focusProperties { canFocus = false }.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose)
    )
    Column(
        Modifier
            .align(Alignment.CenterEnd)
            .tvFocusTrap(true, current, list)
            .fillMaxHeight()
            .widthIn(min = 360.dp, max = 460.dp)
            .fillMaxWidth(0.4f)
            .background(panelColor)
            // Swallow clicks so they don't reach the close area behind
            .focusProperties { canFocus = false }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .padding(top = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
          // Scrolls sideways when the panel is narrow (phones)
          val tabs = rememberScrollState()
          // The last one is out of sight there
          LaunchedEffect(tab, tabs.maxValue) { if (tab == PanelTab.Together) tabs.scrollTo(tabs.maxValue) }
          Row(Modifier.weight(1f).horizontalScroll(tabs), verticalAlignment = Alignment.CenterVertically) {
            PanelTab.entries.filter { it != PanelTab.Together || model.shareable }.forEach { t ->
                val count = when (t) {
                    PanelTab.Sources -> ui.links.size
                    PanelTab.Subtitles -> ownSubtitles(ui, playback).size + ui.subtitles.size + ui.localSubtitles.size
                    PanelTab.Audio -> model.audioChoices()?.first?.size ?: playback.audioTracks.count { it.id >= 0 }
                    PanelTab.Together -> room.room?.takeIf { room.joined }?.members?.size ?: 0
                }
                val selected = t == tab
                Column(
                    Modifier.clickable { onTab(t) }.padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (count > 0) "${t.label} $count" else t.label,
                        color = if (selected) Color.White else dim,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.height(2.dp).width(28.dp).background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent))
                }
            }
          }
            // Remotes have Back
            if (!Platform.isTv) IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
        }
        when (tab) {
            PanelTab.Sources -> SourcesTab(ui, model, current, list, onPicked)
            PanelTab.Subtitles -> SubtitlesTab(ui, playback, model, current, list)
            PanelTab.Audio -> AudioTab(playback, model, current, list)
            PanelTab.Together -> RoomTab(room, together, model, current)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourcesTab(ui: PlayerUiState, model: PlayerModel, current: FocusRequester, list: FocusRequester, onPicked: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var quality by remember { mutableStateOf<String?>(null) }

    val all = ui.links.mapIndexed { i, link -> Triple(i, link.info(), bucket(link.quality)) }
    val counts = all.groupingBy { it.third }.eachCount()
    val q = query.trim().lowercase()
    val shown = all.filter { (_, info, b) ->
        (quality == null || b == quality) &&
            (q.isEmpty() || q.split(' ').all { word ->
                listOfNotNull(info.title, info.fileName, info.size, info.format, info.quality, info.tags.joinToString(" "))
                    .any { it.lowercase().contains(word) }
            })
    }
    val settings by SettingsStore.state.collectAsState()
    // Best first by the user's preferences; starred servers also get their own group at the top
    val rank = SourcePreferences.order(ui.links, shown.map { it.first }, settings).withIndex().associate { it.value to it.index }
    val ordered = shown.sortedBy { rank[it.first] ?: Int.MAX_VALUE }
    val starred = ordered.filter { SourcePreferences.preferredRank(it.second, settings) != null }
    // By size: one list across qualities, or the largest of each would be spread over the groups
    val sort = SourceSort.of(settings.sourceSort, all.map { it.second })
    val groups = ordered.filter { it !in starred }.groupBy { it.third }.toSortedMap(compareBy { bucketOrder.indexOf(it) })

    Column(Modifier.fillMaxSize()) {
        if (ui.loadingLinks || ui.refreshing) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(2.dp))
            Text(
                if (ui.refreshing) "Searching again, the video keeps playing…" else "Still finding sources, ${ui.links.size} so far",
                color = dim,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        } else if (ui.foundAt != null) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Found ${foundAgo(ui.foundAt)}" + if (ui.hidden.isEmpty()) "" else " · ${ui.hidden.size} in other qualities hidden",
                    color = dim,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { model.searchAgain() }) { Text("Search again") }
            }
        }
        if (ui.links.size > 6) {
            TvTextFieldBox(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) { fieldModifier ->
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Filter by server, size, codec…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "Clear") } },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White),
                modifier = fieldModifier,
            )
            }
            if (counts.size > 1) {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    QualityChip("All ${all.size}", quality == null) { quality = null }
                    bucketOrder.filter { it in counts }.forEach { b ->
                        QualityChip("$b ${counts.getValue(b)}", quality == b) { quality = if (quality == b) null else b }
                    }
                }
            }
        }
        if (SourceSort.canSort(all.map { it.second })) SourceSortChips(sort, Modifier.padding(horizontal = 16.dp), Color.White)

        if (ui.links.isEmpty()) {
            Text(
                if (ui.loadingLinks) "Looking for sources…" else "No sources were found.",
                color = dim,
                modifier = Modifier.padding(16.dp),
            )
            return
        }

        val sections = when {
            sort != SourceSort.Default -> listOf("${sort.label} first" to sort.sort(ordered) { it.second }).filter { it.second.isNotEmpty() }
            else -> (if (starred.isNotEmpty()) listOf("Your servers" to starred) else emptyList()) + groups.toList()
        }
        // Remotes start on the playing source, so the list opens where it is, with its heading or the row before it
        val opensAt = remember {
            if (!Platform.isTv) 0
            else (sections.flatMap { (_, rows) -> listOf(-1) + rows.map { it.first } }.indexOf(ui.current ?: -2) - 1).coerceAtLeast(0)
        }
        val scroll = rememberLazyListState(opensAt)
        ScrollToTopOnChange(sort, scroll)
        LazyColumn(
            Modifier.focusRequester(list).focusRestorer(current),
            state = scroll,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp),
        ) {
            sections.forEach { (b, rows) ->
                item(key = "header-$b") {
                    Text(
                        "$b · ${rows.size}",
                        color = dim,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp),
                    )
                }
                items(rows, key = { "link-${it.first}" }) { (index, info, _) ->
                    SourceRow(
                        info = info,
                        rawName = ui.links[index].name,
                        playing = index == ui.current,
                        failed = index in ui.failed,
                        preferred = SourcePreferences.preferredRank(info, settings) != null,
                        avoided = SourcePreferences.isAvoided(info, settings),
                        modifier = if (index == ui.current) Modifier.focusRequester(current) else Modifier,
                    ) {
                        model.playLink(index)
                        onPicked()
                    }
                }
            }
            if (shown.isEmpty()) {
                item { Text("No sources match.", color = dim, modifier = Modifier.padding(8.dp)) }
            }
        }
    }
}

@Composable
private fun QualityChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        colors = FilterChipDefaults.filterChipColors(labelColor = Color.White),
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SourceRow(
    info: SourceInfo,
    rawName: String,
    playing: Boolean,
    failed: Boolean,
    preferred: Boolean = false,
    avoided: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tv = Platform.isTv
    val primary = MaterialTheme.colorScheme.primary
    // Prefer or avoid this server for every title: by provider name ("MovieBox")
    val name = info.provider
    val prefer: @Composable () -> Unit = {
        IconButton(onClick = { SourcePreferences.togglePreferred(name) }, modifier = Modifier.size(32.dp)) {
            Icon(
                if (preferred) Icons.Default.Star else Icons.Default.StarBorder,
                if (preferred) "Stop preferring $name" else "Prefer $name",
                tint = if (preferred) Color(0xFFFFC107) else dim,
                modifier = Modifier.size(18.dp),
            )
        }
    }
    val avoid: @Composable () -> Unit = {
        IconButton(onClick = { SourcePreferences.toggleAvoided(name) }, modifier = Modifier.size(32.dp)) {
            Icon(
                Icons.Default.Block,
                if (avoided) "Stop avoiding $name" else "Avoid $name",
                tint = if (avoided) MaterialTheme.colorScheme.error else dim,
                modifier = Modifier.size(16.dp),
            )
        }
    }
    // The full original name on hover, for anyone who wants every detail
    HoverTooltip(rawName) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (playing) primary.copy(alpha = 0.22f) else rowColor,
                modifier = modifier.weight(1f).padding(vertical = 3.dp).alpha(if ((failed || avoided) && !playing) 0.55f else 1f),
                onClick = onClick,
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            info.title,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val details = listOfNotNull(info.size, info.format) + info.tags
                        if (details.isNotEmpty() || playing || failed) {
                            Spacer(Modifier.height(6.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                // Status first, so it is seen before the details
                                if (playing) StatusTag(Icons.Default.Check, "Playing", primary)
                                else if (failed) StatusTag(Icons.Default.ErrorOutline, "Didn't play", MaterialTheme.colorScheme.error)
                                details.forEach { Tag(it, if (it in lowQualityTags) warning else dim) }
                            }
                        }
                        info.fileName?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, color = dim, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        info.quality?.let {
                            Text(
                                it,
                                color = Color.Black,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 10.dp).background(Color.White.copy(alpha = 0.9f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (!tv) Row {
                            prefer()
                            avoid()
                        }
                    }
                }
            }
            // Beside the row on TV: a remote can't move into buttons inside a row that is a button itself
            if (tv) Row(Modifier.padding(start = 4.dp)) {
                prefer()
                avoid()
            }
        }
    }
}

@Composable
private fun StatusTag(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, color: Color) {
    Row(
        Modifier.background(color.copy(alpha = 0.18f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(3.dp))
        Text(text, color = color, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Tag(text: String, color: Color) {
    Text(
        text,
        color = color,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.background(color.copy(alpha = 0.14f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun TrackRow(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else rowColor,
        modifier = modifier.fillMaxWidth().padding(vertical = 3.dp),
        onClick = onClick,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (selected) Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * The subtitles inside the video. A download's are left out when the app has them as files, which it draws itself: each would be listed twice.
 */
private fun ownSubtitles(ui: PlayerUiState, playback: PlaybackState) =
    if (ui.offlineFile != null && ui.localSubtitles.any { DownloadManager.isInsideVideo(it.file) }) emptyList() else playback.subtitleTracks

@Composable
private fun SubtitlesTab(ui: PlayerUiState, playback: PlaybackState, model: PlayerModel, current: FocusRequester, list: FocusRequester) {
    if (model.player == null) return
    val opensAt = remember {
        // Off, timing and look come first, then the video's own, files, and (under a heading) the provider's
        val own = ownSubtitles(ui, playback)
        val local = ui.localSubtitles.indexOfFirst { it.file.path == ui.shown?.key }
        val provided = ui.subtitles.filter { ui.loadedSubtitles[it.url] !is SubtitleLoad.Failed }.sortedBy { it.lang.lowercase() }.indexOfFirst { it.url == ui.shown?.key }
        trackStart(when {
            local >= 0 -> 3 + own.size + local
            provided >= 0 -> 4 + own.size + ui.localSubtitles.size + provided
            ui.shown == null && playback.subtitleTrack >= 0 -> 3 + own.indexOfFirst { it.id == playback.subtitleTrack }
            else -> 0
        })
    }
    LazyColumn(Modifier.focusRequester(list).focusRestorer(current), state = rememberLazyListState(opensAt), contentPadding = PaddingValues(12.dp)) {
        val off = playback.subtitleTrack < 0 && ui.shown == null
        item { TrackRow("Off", off, startIf(off, current)) { model.subtitlesOff() } }
        item { SubtitleTiming(ui.subtitleDelayMs, enabled = !off, model::setSubtitleDelay) }
        item { Column { SubtitleLookSection() } }
        items(ownSubtitles(ui, playback), key = { "sub-${it.id}" }) { t ->
            TrackRow(t.name, t.id == playback.subtitleTrack, startIf(t.id == playback.subtitleTrack, current)) { model.pickSubtitleTrack(t.id) }
        }
        items(ui.localSubtitles, key = { "local-${it.file.path}" }) { sub ->
            val selected = ui.shown?.key == sub.file.path
            TrackRow(sub.name, selected, startIf(selected, current)) { model.showLocalSubtitle(sub) }
        }
        if (ui.subtitles.isNotEmpty()) {
            // Working ones first by language; ones whose site failed are tucked away at the end
            val failed = ui.subtitles.filter { ui.loadedSubtitles[it.url] is SubtitleLoad.Failed }
            val usable = ui.subtitles.filter { it !in failed }.sortedBy { it.lang.lowercase() }
            val checking = usable.count { ui.loadedSubtitles[it.url] == null || ui.loadedSubtitles[it.url] == SubtitleLoad.Loading }
            item {
                Text(
                    if (checking > 0) "From the provider · checking $checking…" else "From the provider",
                    color = dim,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 16.dp, start = 4.dp, bottom = 4.dp),
                )
            }
            val counts = mutableMapOf<String, Int>()
            val labelled = usable.map { sub ->
                val n = (counts[sub.lang] ?: 0) + 1
                counts[sub.lang] = n
                sub to if (n > 1) "${sub.lang} $n" else sub.lang
            }
            items(labelled, key = { "provider-${it.first.url}" }) { (sub, label) ->
                val status = when (ui.loadedSubtitles[sub.url]) {
                    SubtitleLoad.Loading -> " · loading…"
                    is SubtitleLoad.Ready -> ""
                    else -> " · checking…"
                }
                val selected = ui.shown?.key == sub.url
                SubtitleRow(label + status, SubtitleFiles.host(sub), selected, startIf(selected, current)) { model.loadSubtitle(sub) }
            }
            if (failed.isNotEmpty()) {
                item {
                    var open by remember { mutableStateOf(false) }
                    Column {
                        TextButton(onClick = { open = !open }) {
                            Text("Unavailable (${failed.size}) ${if (open) "▾" else "▸"}", color = dim)
                        }
                        if (open) failed.forEach { sub ->
                            val reason = (ui.loadedSubtitles[sub.url] as? SubtitleLoad.Failed)?.reason ?: ""
                            Text(
                                "${sub.lang} · ${SubtitleFiles.host(sub)} · $reason",
                                color = dim,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        } else if (ownSubtitles(ui, playback).isEmpty() && ui.localSubtitles.isEmpty()) {
            item { Text("This source has no subtitles.", color = dim, modifier = Modifier.padding(8.dp)) }
        }

        item { SectionLabel("More subtitles") }
        item { TrackRow("Load from file…", selected = false) { model.loadSubtitleFile() } }
        when (val online = ui.online) {
            OnlineSubtitleSearch.Idle -> item { TrackRow("Search OpenSubtitles", selected = false) { model.searchOnlineSubtitles() } }
            OnlineSubtitleSearch.Searching -> item { Text("Searching OpenSubtitles…", color = dim, modifier = Modifier.padding(8.dp)) }
            is OnlineSubtitleSearch.Failed -> {
                item { Text(online.reason, color = dim, modifier = Modifier.padding(8.dp)) }
                item { TrackRow("Search OpenSubtitles again", selected = false) { model.searchOnlineSubtitles() } }
            }
            is OnlineSubtitleSearch.Found -> {
                item { SectionLabel("OpenSubtitles · ${online.subtitles.size}") }
                val counts = mutableMapOf<String, Int>()
                val labelled = online.subtitles.map { sub ->
                    val n = (counts[sub.lang] ?: 0) + 1
                    counts[sub.lang] = n
                    sub to if (n > 1) "${sub.lang} $n" else sub.lang
                }
                items(labelled, key = { "online-${it.first.url}" }) { (sub, label) ->
                    val status = when (val load = ui.loadedSubtitles[sub.url]) {
                        SubtitleLoad.Loading -> " · loading…"
                        is SubtitleLoad.Failed -> " · ${load.reason}"
                        else -> ""
                    }
                    SubtitleRow(label + status, "opensubtitles.org", ui.shown?.key == sub.url, startIf(ui.shown?.key == sub.url, current)) { model.loadSubtitle(sub) }
                }
            }
        }
    }
}

/** Moves subtitles that come too early or too late, in steps small enough to match lips. */
@Composable
private fun SubtitleTiming(delayMs: Long, enabled: Boolean, onChange: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).background(rowColor, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Timing", color = if (enabled) Color.White else dim)
                Text(
                    when {
                        delayMs == 0L -> "As written"
                        delayMs > 0 -> "%.2f s later".format(delayMs / 1000.0)
                        else -> "%.2f s earlier".format(-delayMs / 1000.0)
                    },
                    color = dim, style = MaterialTheme.typography.labelSmall,
                )
            }
            if (delayMs != 0L) TextButton(onClick = { onChange(0) }) { Text("Reset") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            listOf(-1000L to "−1 s", -250L to "−¼ s", 250L to "+¼ s", 1000L to "+1 s").forEach { (step, label) ->
                TextButton(onClick = { onChange(delayMs + step) }, enabled = enabled) { Text(label) }
            }
        }
    }
}

@Composable
private fun SubtitleLookSection() {
    var open by rememberSaveable { mutableStateOf(false) }
    TrackRow(if (open) "Size and look ▾" else "Size and look ▸", selected = false) { open = !open }
    if (open) Column(Modifier.padding(horizontal = 8.dp).padding(bottom = 8.dp)) { SubtitleLook(dim) }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        color = dim,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(top = 16.dp, start = 4.dp, bottom = 4.dp),
    )
}

/** Marks the current track's row as where a remote starts. */
private fun startIf(selected: Boolean, current: FocusRequester): Modifier = if (selected) Modifier.focusRequester(current) else Modifier

/** Where a track list opens, for the remote to start on row [index]: with the row before it in view. */
private fun trackStart(index: Int): Int = if (Platform.isTv) (index - 1).coerceAtLeast(0) else 0

@Composable
private fun AudioTab(playback: PlaybackState, model: PlayerModel, current: FocusRequester, list: FocusRequester) {
    val player = model.player ?: return
    // An HLS stream the player got one language of: list them all, picking one reloads the stream
    model.audioChoices()?.let { (names, playing) ->
        val opensAt = remember { trackStart(names.indexOf(playing) + 1) }
        LazyColumn(Modifier.focusRequester(list).focusRestorer(current), state = rememberLazyListState(opensAt), contentPadding = PaddingValues(12.dp)) {
            item { ClearDialogueRow() }
            items(names, key = { "hls-audio-$it" }) { name ->
                TrackRow(name, name == playing, startIf(name == playing, current)) { model.pickHlsAudio(name) }
            }
        }
        return
    }
    val tracks = playback.audioTracks.filter { it.id >= 0 }
    val opensAt = remember { trackStart(tracks.indexOfFirst { it.id == playback.audioTrack } + 1) }
    LazyColumn(Modifier.focusRequester(list).focusRestorer(current), state = rememberLazyListState(opensAt), contentPadding = PaddingValues(12.dp)) {
        item { ClearDialogueRow() }
        if (tracks.isEmpty()) {
            item { Text("This source has a single audio track.", color = dim, modifier = Modifier.padding(8.dp)) }
        }
        items(tracks, key = { "audio-${it.id}" }) { t ->
            TrackRow(t.name, t.id == playback.audioTrack, startIf(t.id == playback.audioTrack, current)) { model.pickAudio(t) }
        }
    }
}

@Composable
private fun ClearDialogueRow() {
    val on = com.lagradost.cloudstream4.desktop.data.SettingsStore.state.collectAsState().value.clearDialogue
    TrackRow("Clearer dialogue", on) { com.lagradost.cloudstream4.desktop.data.SettingsStore.update { it.copy(clearDialogue = !on) } }
}

@Composable
private fun SubtitleRow(label: String, host: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else rowColor,
        modifier = modifier.fillMaxWidth().padding(vertical = 3.dp),
        onClick = onClick,
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, color = Color.White)
                if (host.isNotEmpty()) Text(host, color = dim, style = MaterialTheme.typography.labelSmall)
            }
            if (selected) Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        }
    }
}

private fun foundAgo(at: Long): String {
    val minutes = (System.currentTimeMillis() - at) / 60_000
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 120 -> "an hour ago"
        else -> "${minutes / 60} hours ago"
    }
}
