package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.EpisodeResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.data.LibraryStore

/** The player's [PlayerScreen] menu id for the episodes shelf. */
internal const val EPISODES_MENU = "episodes"

/** Season numbers with the names to show for them; empty for a show without seasons. */
internal fun seasonTabs(numbers: List<Int?>, show: LoadResponse?): List<Pair<Int?, String>> {
    val seasons = numbers.distinct()
    if (seasons.size <= 1 && seasons.firstOrNull() == null) return emptyList()
    val names = (show as? EpisodeResponse)?.seasonNames.orEmpty()
    return seasons.map { s ->
        val named = names.firstOrNull { it.season == s }
        s to (named?.name ?: "Season ${named?.displaySeason ?: s ?: "?"}")
    }
}

/**
 * Adds up mouse wheel and trackpad movement into single gestures. A trackpad goes on sending events
 * for a while after the fingers leave it, so one gesture lasts until the events pause.
 */
internal class WheelGesture {
    private var total = 0f
    private var lastAt = Long.MIN_VALUE / 2

    /** True when this event begins a new gesture. */
    var started = false
        private set

    /** Adds an event, and returns how far its gesture has gone. One notch of a mouse wheel is 1. */
    fun add(delta: Float, nowMs: Long): Float {
        started = nowMs - lastAt > PAUSE_MS
        if (started) total = 0f
        lastAt = nowMs
        total += delta
        return total
    }

    /** Goes on with the gesture [other] was in: its next event isn't the start of a new one. */
    fun continueFrom(other: WheelGesture) {
        lastAt = other.lastAt
    }

    companion object {
        const val PAUSE_MS = 180L
    }
}

/**
 * The show's episodes over the lower part of the video, which keeps playing above them, like
 * YouTube's videos below a fullscreen one. Closes on Escape or Back (handled by the player), a click
 * on the video, or scrolling up past the top.
 */
@Composable
internal fun BoxScope.PlayerEpisodes(
    visible: Boolean,
    ui: PlayerUiState,
    model: PlayerModel,
    /** The scroll over the video, which opens this. */
    opening: WheelGesture,
    onClose: () -> Unit,
    /** An episode was chosen; also closes it. */
    onPicked: () -> Unit = onClose,
) {
    if (visible) {
        val wheel = remember { WheelGesture() }
        Box(
            Modifier.fillMaxSize().focusProperties { canFocus = false }
                .onPointerEvents { e ->
                    if (e.type != PointerEventType.Scroll) return@onPointerEvents
                    val change = e.changes.first()
                    opening.add(change.scrollDelta.y, change.uptimeMillis)
                    if (wheel.add(change.scrollDelta.y, change.uptimeMillis) <= -1f) onClose()
                }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose)
        )
    }
    AnimatedVisibility(
        visible,
        enter = slideInVertically { it / 3 } + fadeIn(),
        exit = slideOutVertically { it / 3 } + fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.62f),
    ) {
        Shelf(visible, ui, model, opening, onClose, onPicked)
    }
}

@Composable
private fun Shelf(open: Boolean, ui: PlayerUiState, model: PlayerModel, opening: WheelGesture, onClose: () -> Unit, onPicked: () -> Unit) {
    val library by LibraryStore.state.collectAsState()
    val seasons = remember(ui.episodes) { seasonTabs(ui.episodes.map { it.season }, model.show) }
    var season by remember(ui.episodes) { mutableStateOf(ui.episodes[ui.index].season) }
    val shown = remember(ui.episodes, season) {
        ui.episodes.withIndex().filter { seasons.isEmpty() || it.value.season == season }
    }
    // Opens at the playing episode; another season opens at its top
    val grid = remember(ui.episodes, season) {
        LazyGridState(firstVisibleItemIndex = shown.indexOfFirst { it.index == ui.index }.coerceAtLeast(0))
    }
    val playingFocus = remember { FocusRequester() }
    val gridFocus = remember { FocusRequester() }

    val close by rememberUpdatedState(onClose)
    val latestGrid by rememberUpdatedState(grid)
    // Touch: pulling the list down past its top closes it
    val pullDistance = with(LocalDensity.current) { 56.dp.toPx() }
    val pullToClose = remember {
        object : NestedScrollConnection {
            var pulled = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                pulled = if (available.y > 0f) pulled + available.y else 0f
                if (pulled > pullDistance) {
                    pulled = 0f
                    close()
                }
                return Offset.Zero
            }
        }
    }
    val wheel = remember { WheelGesture() }
    // The scroll that opened the shelf goes on for a moment: it mustn't scroll the list as well
    val openedAt = remember { System.currentTimeMillis() }
    var openingScroll by remember { mutableStateOf(true) }
    var scrolled by remember { mutableStateOf(false) }
    var fromTop by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            // Opens on the playing episode, and the remote stays here. Not while it slides away
            .tvFocusTrap(active = open, playingFocus, gridFocus)
            .background(Color(0xF2101010), RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
            // Swallow clicks so they don't reach the close area behind
            .focusProperties { canFocus = false }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .onPointerEvents(PointerEventPass.Initial) { e ->
                if (e.type != PointerEventType.Scroll) return@onPointerEvents
                val change = e.changes.first()
                // However late the first event comes, it can still be the opening scroll's
                if (!scrolled) wheel.continueFrom(opening)
                scrolled = true
                val total = wheel.add(change.scrollDelta.y, change.uptimeMillis)
                val sinceOpened = System.currentTimeMillis() - openedAt
                if (openingScroll) {
                    // Over once the events pause; a wheel turned steadily only waits a short while
                    if (sinceOpened < WheelGesture.PAUSE_MS || (!wheel.started && sinceOpened < 1_200)) {
                        e.changes.forEach { it.consume() }
                        return@onPointerEvents
                    }
                    openingScroll = false
                }
                // Only a gesture that began at the top closes it, not a long scroll up that arrives there
                if (wheel.started) fromTop = !latestGrid.canScrollBackward
                if (fromTop && total <= -1f && !latestGrid.canScrollBackward) close()
            }
            .then(if (Platform.isTouch) Modifier.nestedScroll(pullToClose) else Modifier),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (seasons.size > 1) {
                LazyRow(
                    Modifier.weight(1f),
                    state = rememberLazyListState(seasons.indexOfFirst { it.first == season }.coerceAtLeast(0)),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(seasons) { (number, name) -> SeasonChip(name, number == season) { season = number } }
                }
            } else {
                Text("Episodes", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            }
            // Remotes have Back
            if (!Platform.isTv) IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
        }
        val show = model.show
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (appLayout.compact) 150.dp else 210.dp),
            state = grid,
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.fillMaxSize().focusRequester(gridFocus),
        ) {
            items(shown, key = { it.index }) { (index, episode) ->
                val progress = library.progress(model.request.apiName, episode.data)
                val playing = index == ui.index
                EpisodeTile(
                    episode = episode,
                    image = episode.posterUrl ?: show?.backgroundPosterUrl ?: model.request.posterUrl,
                    // As on the title's page: the show's headers are for its own pictures
                    headers = if (episode.posterUrl != null) null else model.request.posterHeaders,
                    progress = progress?.progress,
                    finished = progress?.finished == true,
                    playing = playing,
                    modifier = if (playing) Modifier.focusRequester(playingFocus) else Modifier,
                ) {
                    onPicked()
                    model.playEpisode(index)
                }
            }
        }
    }
}

@Composable
private fun SeasonChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val highlighted by interaction.collectIsHighlightedAsState()
    Text(
        text,
        color = if (selected) Color.Black else Color.White,
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = if (selected) 1f else if (highlighted) 0.28f else 0.14f))
            .clickable(interactionSource = interaction, indication = tvIndication, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun EpisodeTile(
    episode: PlayableEpisode,
    image: String?,
    headers: Map<String, String>?,
    progress: Float?,
    finished: Boolean,
    playing: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val primary = MaterialTheme.colorScheme.primary
    Column(modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .tvLift(interaction, hoverScale = 1.04f, cornerRadius = 10.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF262626))
                .then(if (playing) Modifier.border(2.dp, primary, RoundedCornerShape(10.dp)) else Modifier),
        ) {
            RemoteImage(image, headers, Modifier.fillMaxSize())
            if (playing) {
                Text(
                    "Now playing",
                    color = MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                        .background(primary, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            } else if (finished) {
                Icon(Icons.Default.CheckCircle, "Watched", tint = Color.White, modifier = Modifier.align(Alignment.TopStart).padding(8.dp).size(20.dp))
            }
            if (progress != null && progress > 0f && !finished) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.3f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0.02f, 1f)).background(primary))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val number = episode.episode?.let { "Episode $it" }
        if (number != null && episode.name != null && episode.name != number) {
            Text(number, color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
        Text(
            episode.name ?: number ?: episode.label,
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (playing) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
