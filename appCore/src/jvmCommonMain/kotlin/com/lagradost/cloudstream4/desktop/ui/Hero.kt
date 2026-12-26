package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream4.desktop.data.Bookmark
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.WatchType
import kotlinx.coroutines.delay

/**
 * The Apple TV hero: a full-width backdrop of a featured title with its logo or name, a short
 * summary and the main actions. Slides advance on their own every few seconds and wait while
 * the pointer is over them. Text sits on a scrim towards the page colour, so it stays readable.
 */
@Composable
fun HeroCarousel(items: List<HeroItem>, onFocused: () -> Unit = {}) {
    val nav = LocalNavigator.current
    HeroCarousel(
        items,
        picture = { HeroPicture(it.details?.backgroundPosterUrl ?: it.details?.posterUrl ?: it.search.posterUrl, it.details?.posterHeaders ?: it.search.posterHeaders) },
        onFocused = onFocused,
    ) { HeroText(it) { route -> nav.open(route) } }
}

class HeroPicture(val url: String?, val headers: Map<String, String>? = null)

/** The banner for any page: [text] draws a slide's title and buttons over its [picture]. */
@Composable
internal fun <T> HeroCarousel(
    items: List<T>,
    picture: (T) -> HeroPicture,
    onFocused: () -> Unit = {},
    /** No taller than this, for pages that show something under it at once. */
    maxHeight: Dp = Dp.Unspecified,
    text: @Composable (T) -> Unit,
) {
    if (items.isEmpty()) return
    var index by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHighlightedAsState()
    val background = MaterialTheme.colorScheme.background
    val safeIndex = index.coerceIn(0, items.lastIndex)

    // A remote's focus on the Play or Details button holds the slide too, so it doesn't change under it
    var focusInside by remember { mutableStateOf(false) }
    LaunchedEffect(safeIndex, hovered, focusInside, items.size) {
        if (!hovered && !focusInside && items.size > 1) {
            delay(8_000)
            index = (safeIndex + 1) % items.size
        }
    }

    val phone = phoneLook
    BoxWithConstraints(
        Modifier.fillMaxWidth().then(if (phone) Modifier.padding(horizontal = PhoneMargin, vertical = 12.dp) else Modifier).hoverable(interaction)
            .onFocusChanged {
                // A remote landing on the hero shows all of it, from the top
                if (it.hasFocus && !focusInside) onFocused()
                focusInside = it.hasFocus
            }
            // Touch: swipe sideways for the next or previous title
            .pointerInput(items.size) {
                var total = 0f
                detectHorizontalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = {
                        if (total < -60f) index = (index.coerceIn(0, items.lastIndex) + 1) % items.size
                        else if (total > 60f) index = (index.coerceIn(0, items.lastIndex) - 1 + items.size) % items.size
                    },
                ) { _, amount -> total += amount }
            },
    ) {
        val compact = appLayout.compact
        val tv = com.lagradost.cloudstream4.desktop.Platform.isTv
        val usual = if (compact) (maxWidth * 1.15f).coerceIn(420.dp, 560.dp)
        // TVs: leaves room for the first row under it
        else if (tv) (maxWidth * 0.31f).coerceIn(280.dp, 360.dp) else (maxWidth * 0.48f).coerceIn(380.dp, 620.dp)
        // Phones: a square picture inside the margins, higher when the text on it is larger
        val square = maxWidth.coerceIn(300.dp, 420.dp) * (1f + (LocalDensity.current.fontScale - 1f).coerceIn(0f, 1f) * 0.7f)
        val height = if (phone) square else if (maxHeight.isSpecified) minOf(usual, maxHeight) else usual
        Box(Modifier.fillMaxWidth().height(height)) {
            Crossfade(targetState = safeIndex, animationSpec = tween(700)) { i ->
                val shown = picture(items[i])
                // A portrait poster sits whole on the right, clear of the title text on the left
                WideImage(
                    shown.url,
                    shown.headers,
                    Modifier.fillMaxSize(),
                    fitAlignment = BiasAlignment(0.75f, 0f),
                )
            }
            if (phone) Box(Modifier.fillMaxSize().background(tileScrim))
            else {
                Box(Modifier.fillMaxSize().background(leftScrim(background)))
                Box(Modifier.fillMaxSize().background(bottomScrim(background)))
            }

            // The old title fades out before the new one fades in, so two never overlap
            AnimatedContent(
                targetState = safeIndex,
                transitionSpec = { fadeIn(tween(280, delayMillis = 180)) togetherWith fadeOut(tween(180)) },
                modifier = Modifier.align(Alignment.BottomStart).then(
                    if (phone) Modifier.padding(start = 14.dp, end = 14.dp, bottom = if (items.size > 1) 38.dp else 14.dp)
                    else if (compact) Modifier.padding(start = appLayout.gutter, bottom = 40.dp, end = appLayout.gutter)
                    else if (tv) Modifier.padding(start = appLayout.gutter, bottom = 22.dp, end = appLayout.gutter)
                    else Modifier.padding(start = 72.dp, bottom = 44.dp, end = 72.dp)
                ),
            ) { i -> if (phone) CompositionLocalProvider(LocalContentColor provides Color.White) { text(items[i]) } else text(items[i]) }

            if (items.size > 1 && tv) {
                // TV: previous and next on the same line as Play and Details, so the remote reaches
                // them by pressing right; they stay put while the slide changes, so focus does too
                Row(
                    Modifier.align(Alignment.BottomEnd).padding(end = appLayout.gutter, bottom = 22.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous") {
                        index = (safeIndex - 1 + items.size) % items.size
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        items.indices.forEach { i -> Dot(i == safeIndex) { index = i } }
                    }
                    GlassButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next") {
                        index = (safeIndex + 1) % items.size
                    }
                }
            } else if (items.size > 1) {
                Row(
                    // Phones: under the buttons, centred; wider screens: bottom right
                    if (phone) Modifier.align(Alignment.BottomStart).padding(start = 11.dp, bottom = 4.dp)
                    else if (compact) Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)
                    else Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 52.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items.indices.forEach { i -> Dot(i == safeIndex) { index = i } }
                }
                AnimatedVisibility(hovered, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.CenterStart).padding(start = 12.dp)) {
                    GlassButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous") {
                        index = (safeIndex - 1 + items.size) % items.size
                    }
                }
                AnimatedVisibility(hovered, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp)) {
                    GlassButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next") {
                        index = (safeIndex + 1) % items.size
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroText(item: HeroItem, open: (Route) -> Unit) {
    val details = item.details
    val library by LibraryStore.state.collectAsState()
    val bookmark = library.bookmark(item.search.apiName, item.search.url)

    val tv = com.lagradost.cloudstream4.desktop.Platform.isTv
    Column(Modifier.widthIn(max = if (tv) 520.dp else 620.dp)) {
        val meta = listOfNotNull(
            details?.year?.toString(),
            (details?.type ?: item.search.type)?.label,
            details?.duration?.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
            details?.score?.toStringNull(0.1, 10, 1)?.let { "★ $it" },
            details?.tags?.map(::plainText)?.filter { it.isNotBlank() }?.take(3)?.takeIf { it.isNotEmpty() }?.joinToString(", "),
        )
        HeroSummary(details?.name ?: item.search.name, details?.logoUrl, details?.posterHeaders, meta, details?.plot)
        ButtonRow {
            val detailsRoute = Route.Details(item.search.apiName, item.search.url, item.search.name)
            PrimaryCapsuleButton("Play", Icons.Default.PlayArrow, Modifier.tvRemember("hero|play|${item.search.url}")) {
                // Movies play straight away (resuming where you were); shows open their page to choose an episode
                val data = (details as? MovieLoadResponse)?.dataUrl ?: (details as? LiveStreamLoadResponse)?.dataUrl
                if (details != null && data != null) {
                    val resume = library.progress(item.search.apiName, data)?.takeIf { !it.finished }?.resumeMs ?: 0
                    open(
                        Route.Player(
                            PlayRequest(
                                item.search.apiName, details.url, details.name, details.posterUrl, details.posterHeaders,
                                listOf(PlayableEpisode(data, null, null, null)), 0, resume,
                            )
                        )
                    )
                } else {
                    open(detailsRoute)
                }
            }
            GlassButton(Icons.Outlined.Info, "Details", text = "Details", modifier = Modifier.tvRemember("hero|details|${item.search.url}")) { open(detailsRoute) }
            GlassButton(if (bookmark != null) Icons.Default.Check else Icons.Default.Add, if (bookmark != null) "In Library" else "Add to Library") {
                if (bookmark != null) {
                    LibraryStore.setBookmark(null, item.search.apiName, item.search.url)
                } else {
                    LibraryStore.setBookmark(
                        Bookmark(
                            url = item.search.url,
                            apiName = item.search.apiName,
                            name = details?.name ?: item.search.name,
                            posterUrl = details?.posterUrl ?: item.search.posterUrl,
                            posterHeaders = details?.posterHeaders ?: item.search.posterHeaders,
                            type = (details?.type ?: item.search.type)?.name,
                            watchType = WatchType.PLANTOWATCH,
                        ),
                        item.search.apiName,
                        item.search.url,
                    )
                }
            }
        }
    }
}

/** A slide's title, facts and the first lines of its plot. */
@Composable
internal fun HeroSummary(
    name: String, logo: String?, headers: Map<String, String>?, meta: List<String>, plot: String?,
    nameLines: Int = 2,
    plotLines: Int = if (appLayout.compact || com.lagradost.cloudstream4.desktop.Platform.isTv) 2 else 3,
) {
    val tv = com.lagradost.cloudstream4.desktop.Platform.isTv
    Column {
        if (logo != null) {
            RemoteImage(
                logo, headers,
                Modifier.heightIn(max = if (tv) 76.dp else if (appLayout.compact) 96.dp else 140.dp).widthIn(max = if (tv) 280.dp else 420.dp),
                contentScale = ContentScale.Fit,
                placeholder = false,
            )
        } else {
            Text(
                plainText(name),
                style = if (tv) MaterialTheme.typography.headlineMedium else if (appLayout.compact) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displayMedium,
                color = Color.White,
                maxLines = nameLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(if (tv) 6.dp else 12.dp))
        if (meta.isNotEmpty()) {
            Text(meta.joinToString("  ·  "), style = if (tv) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(if (tv) 6.dp else 10.dp))
        }
        // A few lines only: the plot's line breaks become spaces so they don't use them up
        plot?.let(::plainText)?.replace(Regex("\\s*\\n+\\s*"), "  ")?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                style = if (tv) MaterialTheme.typography.bodySmall else if (appLayout.compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.85f),
                maxLines = plotLines,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(if (tv) 12.dp else 20.dp))
        }
    }
}
