package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.download.DownloadEntry
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.meta.ImdbInfo
import kotlinx.coroutines.flow.drop

/*
 * Title pages on phones: the picture, the name and the buttons, and below them the rest in tabs.
 * The page scrolls until the tabs' names are at the top, and then the tab does.
 */

/** A title's tabs, in this order. Only those with something in them show. */
internal enum class TitlePart(val label: String) { Episodes("episodes"), About("about"), Cast("cast"), Similar("more like this"), Reviews("reviews") }

/** The title as one extension has it. */
internal class OpenTitle(val model: DetailsModel, val state: DetailsState, val response: LoadResponse, val dialogs: DetailsDialogState) {
    val route get() = model.route
    /** The extension's cast, or IMDb's stars when it has none. */
    val cast = response.actors.orEmpty().ifEmpty { state.imdb?.stars.orEmpty().map { ActorData(Actor(it.name, it.image)) } }
}

@Composable
internal fun PhoneTitlePage(
    /** Over the picture: where the page is from. */
    from: String,
    name: String,
    picture: String?,
    headers: Map<String, String>?,
    /** The name as a picture, which goes over the other one. */
    logo: String? = null,
    opened: OpenTitle?,
    plot: String?,
    tags: List<String> = emptyList(),
    info: ImdbInfo?,
    top: @Composable ColumnScope.() -> Unit,
) {
    val nav = LocalNavigator.current
    val parts = buildList {
        if (opened != null && !opened.state.isMovieLike && opened.state.allEpisodes.isNotEmpty()) add(TitlePart.Episodes)
        if (plot != null || info != null || tags.isNotEmpty()) add(TitlePart.About)
        if (!opened?.cast.isNullOrEmpty()) add(TitlePart.Cast)
        if (!opened?.response?.recommendations.isNullOrEmpty()) add(TitlePart.Similar)
        if (opened != null && (info?.rating != null || !opened.state.reviews?.reviews.isNullOrEmpty())) add(TitlePart.Reviews)
    }
    // Theirs, not the pages': IMDb's tabs come later, and the pages are made anew then
    val lists = TitlePart.entries.map { rememberLazyListState() }
    val grid = rememberLazyGridState()
    var chosen by rememberSaveable { mutableStateOf<TitlePart?>(null) }
    val page = rememberLazyListState()
    // On its side the phone is hardly higher than such a picture
    val sideways = phoneSideways

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pictureHeight = if (sideways) 200.dp else maxWidth * 0.625f
        val pageHeight = maxHeight
        val bar = with(LocalDensity.current) { backHeight.roundToPx() }
        var topHeight by remember { mutableIntStateOf(0) }
        // IMDb's ratings make the top higher: once it's out of sight, it stays there
        LaunchedEffect(page, bar) {
            var before = 0
            snapshotFlow { topHeight }.collect {
                if (before > 0 && it > before && page.firstVisibleItemIndex == 0 && page.firstVisibleItemScrollOffset >= before - bar - 4) page.scrollToItem(0, it - bar)
                before = it
            }
        }
        LazyColumn(Modifier.fillMaxSize().nestedScroll(remember(page) { PageFirst(page) }), page) {
            item(key = "top") {
                Column(Modifier.fillMaxWidth().onSizeChanged { topHeight = it.height }) {
                    TitlePicture(name, picture, headers, logo, pictureHeight)
                    Column(Modifier.fillMaxWidth().padding(start = PhoneMargin, end = PhoneMargin, bottom = 18.dp)) {
                        if (logo == null) Text(plainText(name), Modifier.padding(top = 12.dp).semantics { heading() }, style = MaterialTheme.typography.headlineLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        top()
                    }
                }
            }
            if (parts.isNotEmpty()) item(key = "parts") {
                Column(Modifier.height(pageHeight - backHeight).fillMaxWidth()) {
                    key(parts) {
                        val pager: PagerState = rememberTabs(parts.size, parts.indexOf(chosen).coerceAtLeast(0))
                        LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.drop(1).collect { chosen = parts[it.mod(parts.size)] } }
                        TabNames(parts.map { it.label }, pager, size = 0.72f)
                        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.Top) { index ->
                            val part = parts[index.mod(parts.size)]
                            val list = lists[part.ordinal]
                            when (part) {
                                TitlePart.Episodes -> if (opened != null) Episodes(opened, list)
                                TitlePart.About -> About(plot, tags, info, list)
                                TitlePart.Cast -> Cast(opened?.cast.orEmpty(), list)
                                TitlePart.Similar -> Similar(opened?.response?.recommendations.orEmpty().map { it.toPoster() }, grid)
                                TitlePart.Reviews -> LazyColumn(Modifier.fillMaxSize(), list) {
                                    if (opened != null && info != null) item { RatingsAndReviews(info, opened.state.reviews) { opened.dialogs.reviews = true } }
                                }
                            }
                        }
                    }
                }
            }
        }
        // Stays while the page scrolls under it. Past the picture it's the title's own name
        val under = with(LocalDensity.current) { (pictureHeight - backHeight).toPx() }
        val past by remember(under) { derivedStateOf { page.firstVisibleItemIndex > 0 || page.firstVisibleItemScrollOffset > under } }
        Box(Modifier.fillMaxWidth().height(backHeight).then(if (past) Modifier.background(MaterialTheme.colorScheme.background) else Modifier)) {
            SmallTitle(if (past) plainText(name) else from, color = if (past) MaterialTheme.colorScheme.onBackground else Color.White, onBack = nav::back)
        }
    }
}

/** The page takes an upward swipe until only the tabs are left, then the tab under the finger does. */
private class PageFirst(private val page: LazyListState) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (available.y < 0f) Offset(0f, -page.dispatchRawDelta(-available.y)) else Offset.Zero
}

/** [SmallTitle]'s, with an arrow. */
private val backHeight = 54.dp

private val shade = Color(0xFF0B0B0D)

@Composable
private fun TitlePicture(name: String, picture: String?, headers: Map<String, String>?, logo: String?, height: Dp) {
    Box(Modifier.fillMaxWidth().height(height)) {
        RemoteImage(picture, headers, Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to shade.copy(alpha = 0.8f), 0.36f to Color.Transparent)))
        if (logo != null) {
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to shade.copy(alpha = 0.85f))))
            RemoteImage(
                logo, headers,
                Modifier.align(Alignment.BottomStart).padding(horizontal = PhoneMargin, vertical = 14.dp).heightIn(max = 84.dp).widthIn(max = 300.dp).semantics { contentDescription = name; heading() },
                contentScale = ContentScale.Fit, placeholder = false,
            )
        }
    }
}

@Composable
private fun Episodes(opened: OpenTitle, list: LazyListState) {
    val nav = LocalNavigator.current
    val library by LibraryStore.state.collectAsState()
    val downloads by DownloadManager.entries.collectAsState()
    val state = opened.state
    val model = opened.model
    val response = opened.response
    // Progress made on another extension counts here too
    val elsewhere = remember(library.history, response) { library.watchedElsewhere(opened.route.apiName, response.name, response.year, episodic = true) }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "choices") {
            Column {
                if (state.dubOptions.size > 1) PhoneWords(state.dubOptions, state.dub, { it?.name.orEmpty() }) { it?.let(model::selectDub) }
                if (state.seasons.size > 1) PhoneWords(state.seasons, state.seasons.firstOrNull { it.first == state.season }, { it?.second.orEmpty() }) { it?.let { (number) -> model.selectSeason(number) } }
                FlowRow(Modifier.padding(horizontal = PhoneMargin).offset(x = (-12).dp), Arrangement.spacedBy(4.dp)) {
                    SeasonDownloadButton(opened.route, state, downloads) { opened.dialogs.season = true }
                    SeasonWatchedButton(opened.route, state, model, library)
                }
            }
        }
        items(state.episodes, key = { it.playable.data }) { ep ->
            val here = library.progress(opened.route.apiName, ep.playable.data)
            val progress = here ?: elsewhere.firstOrNull { ep.playable.isSame(it) }
            EpisodeRow(
                ep, response.backgroundPosterUrl ?: response.posterUrl, response.posterHeaders, progress?.progress, progress?.finished == true,
                downloads.firstOrNull { it.id == DownloadManager.idFor(opened.route.apiName, ep.playable.data) },
                buttons = { finished, download ->
                    DownloadButton(download, tint = phoneDim) { model.download(ep.playable) }
                    // Watched only on another extension: there is nothing here to forget
                    EpisodeMenu(ep, finished, canUnwatch = here != null, { model.setWatched(listOf(ep.playable), it) }) { model.setWatchedUpTo(ep.playable) }
                },
            ) {
                val start = progress?.takeIf { !it.finished }?.resumeMs ?: 0
                model.playRequest(ep.playable, start)?.let { nav.open(Route.Player(it)) }
            }
        }
    }
}

/** An episode in the list: its picture, its name and number beside it, and what it's about below. */
@Composable
private fun EpisodeRow(
    ep: EpisodeUi, fallbackImage: String?, headers: Map<String, String>?, progress: Float?, finished: Boolean, download: DownloadEntry?,
    buttons: @Composable (Boolean, DownloadEntry?) -> Unit, onClick: () -> Unit,
) {
    val touches = remember { MutableInteractionSource() }
    // Large text goes below the picture, where the row is wide enough for it
    val below = LocalDensity.current.fontScale > 1.4f
    val words: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(ep.playable.name ?: ep.playable.label, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val number = listOfNotNull(ep.playable.episode?.let { "episode $it" }, ep.runTimeMinutes?.let { "$it min" }).joinToString(" · ")
            if (number.isNotEmpty()) Text(number, color = phoneDim, fontSize = 14.sp, lineHeight = 19.sp)
        }
    }
    Column(Modifier.fillMaxWidth().lean(touches).clickable(touches, indication = null, onClickLabel = "Play", role = Role.Button, onClick = onClick).padding(start = PhoneMargin, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(132.dp).aspectRatio(16f / 9f)) {
                RemoteImage(ep.posterUrl ?: fallbackImage, if (ep.posterUrl != null) null else headers, Modifier.fillMaxSize())
                if (finished) Box(Modifier.background(Color.Black.copy(alpha = 0.6f)).padding(4.dp)) { Icon(Icons.Default.CheckCircle, "Watched", Modifier.size(18.dp), tint = Color.White) }
                if (progress != null && progress > 0f && !finished) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.6f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0.02f, 1f)).background(MaterialTheme.colorScheme.primary))
                }
            }
            if (below) Spacer(Modifier.weight(1f)) else words(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp))
            if (below) buttons(finished, download) else Column(horizontalAlignment = Alignment.CenterHorizontally) { buttons(finished, download) }
        }
        if (below) words(Modifier.padding(top = 6.dp, end = 12.dp))
        ep.description?.let { Text(it, Modifier.padding(top = 6.dp, end = 12.dp), color = phoneDim, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun About(plot: String?, tags: List<String>, info: ImdbInfo?, list: LazyListState) {
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
        if (plot != null) item(key = "plot") { Text(plot, Modifier.padding(horizontal = PhoneMargin, vertical = 8.dp), style = MaterialTheme.typography.bodyLarge) }
        if (tags.isNotEmpty()) item(key = "tags") { Text(tags.joinToString(" · "), Modifier.padding(horizontal = PhoneMargin, vertical = 6.dp), color = phoneDim, style = MaterialTheme.typography.bodyMedium) }
        if (info != null) item(key = "facts") { InformationSection(info) }
    }
}

@Composable
private fun Cast(cast: List<ActorData>, list: LazyListState) {
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
        items(cast) { person ->
            Row(Modifier.fillMaxWidth().padding(horizontal = PhoneMargin, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (person.actor.image.isNullOrBlank()) Box(Modifier.size(64.dp).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                    Text(initials(person.actor.name), color = MaterialTheme.colorScheme.onPrimary, fontSize = (24 / LocalDensity.current.fontScale.coerceAtLeast(1f)).sp, fontWeight = FontWeight.Light)
                } else RemoteImage(person.actor.image, null, Modifier.size(64.dp))
                Column(Modifier.padding(start = 14.dp)) {
                    Text(person.actor.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    (person.roleString ?: person.role?.name)?.let { Text(it, color = phoneDim, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}

@Composable
private fun Similar(titles: List<PosterItem>, grid: LazyGridState) {
    val nav = LocalNavigator.current
    LazyVerticalGrid(
        GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), grid, PaddingValues(start = PhoneMargin, end = PhoneMargin, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(titles) { item ->
            BoxWithConstraints { PosterCard(item, maxWidth) { nav.open(Route.Details(item.apiName, item.url, item.name)) } }
        }
    }
}

/** What the title page says on a picture elsewhere, it says on the plain page on phones. */
internal val overPicture: Color @Composable get() = if (phoneLook) LocalContentColor.current else Color.White

/** The page while its extension hasn't answered, or didn't. */
@Composable
internal fun PhoneTitleWaiting(route: Route.Details, error: String?, onRetry: () -> Unit) {
    val nav = LocalNavigator.current
    Column(Modifier.fillMaxSize()) {
        SmallTitle(route.apiName, onBack = nav::back)
        if (error != null) MessageBox("Couldn't open ${route.name}", error, "Try again", onAction = onRetry)
        else {
            Text(plainText(route.name), Modifier.padding(horizontal = PhoneMargin, vertical = 8.dp), style = MaterialTheme.typography.headlineLarge)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

/** [DetailsScreen] on phones. */
@Composable
internal fun PhoneDetails(route: Route.Details, model: DetailsModel, dialogs: DetailsDialogState, playFocus: FocusRequester) {
    val state by model.state.collectAsState()
    val response = state.response
    if (state.loading || state.error != null || response == null) return PhoneTitleWaiting(route, if (state.loading) null else state.error.orEmpty(), model::load)
    PhoneTitlePage(
        from = route.apiName, name = response.name, picture = response.backgroundPosterUrl ?: response.posterUrl, headers = response.posterHeaders, logo = response.logoUrl,
        opened = OpenTitle(model, state, response, dialogs),
        plot = response.plot?.let(::plainText)?.takeIf { it.isNotBlank() } ?: state.imdb?.plot,
        tags = response.tags?.map(::plainText)?.filter { it.isNotBlank() }.orEmpty(),
        info = state.imdb,
    ) {
        Facts(response, state)
        Spacer(Modifier.height(16.dp))
        DetailsButtons(route, response, state, model, playFocus) {}
        state.unsupported?.let { Text(it, Modifier.padding(top = 14.dp), color = MaterialTheme.colorScheme.error) }
    }
}
