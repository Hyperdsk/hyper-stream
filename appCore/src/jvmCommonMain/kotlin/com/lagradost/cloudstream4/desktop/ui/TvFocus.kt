package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.Platform
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Focuses the first of [targets] that is on screen. False when none is. */
internal fun requestFirst(vararg targets: FocusRequester): Boolean =
    targets.any { target -> runCatching { target.requestFocus() }.getOrDefault(false) }

/**
 * TV: a menu over the page. While [active], the remote starts inside it, on the first of [start]
 * that is there, and can't leave it for what's behind; Back closes it. When the focused item goes
 * away (a button that hides, a list that changes) the remote stays in the menu too. Nothing elsewhere.
 */
@Composable
fun Modifier.tvFocusTrap(active: Boolean = true, vararg start: FocusRequester): Modifier {
    if (!Platform.isTv) return this
    val menu = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(active, hasFocus) {
        if (!active || hasFocus) return@LaunchedEffect
        // Once its content is there; a list may take a moment
        repeat(10) {
            delay(50)
            if (requestFirst(*start, menu)) return@LaunchedEffect
        }
    }
    return onFocusChanged { hasFocus = it.hasFocus }
        .focusRequester(menu)
        .focusProperties { onExit = { if (active) cancelFocusChange() } }
        .focusGroup()
}

/** TV: a menu or dialog opens with the remote on this item, when [here]. Nothing elsewhere. */
@Composable
fun Modifier.tvStartHere(here: Boolean = true): Modifier {
    if (!Platform.isTv || !here) return this
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(50)
        requestFirst(focus)
    }
    return focusRequester(focus)
}

/** As [tvStartHere], for a row of a list: only when the page opens, not each time the row scrolls back into view. */
@Composable
internal fun Modifier.tvStartHereOnce(here: Boolean): Modifier {
    if (!Platform.isTv || !here) return this
    var started by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (started) return@LaunchedEffect
        started = true
        delay(50)
        requestFirst(focus)
    }
    return focusRequester(focus)
}

/**
 * TV: when the remote moves into this row, scrolls until all of it shows, with its title and the
 * text under its cards, and clear of a bar of [topInset] over the page. Focus by itself only
 * brings the focused card into view. Nothing elsewhere.
 */
@Composable
fun Modifier.tvShowWhole(topInset: Dp = 0.dp): Modifier {
    if (!Platform.isTv) return this
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val inset = with(LocalDensity.current) { topInset.toPx() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    return bringIntoViewRequester(requester)
        .onSizeChanged { size = it }
        .onFocusChanged {
            // After the card's own scroll, so this one wins
            if (it.hasFocus) scope.launch {
                delay(50)
                requester.bringIntoView(Rect(0f, -inset, size.width.toFloat(), size.height.toFloat()))
            }
        }
}

/**
 * TV: the item the remote was on, kept with the page while another one (a title, the player) is open
 * on top, so Back returns to that item. Compose's own focusRestorer forgets when the page goes away.
 */
internal class PageFocus(
    /** The item to go back to; null once done, or when the page is new. */
    var returnTo: String? = null,
) {
    var last: String? = returnTo

    // The item may already have taken focus by the time the page asks
    private val returning = returnTo != null

    /** Gives the item a moment to appear and take focus. False when there is none, or it's gone. */
    suspend fun returned(): Boolean {
        if (!returning) return false
        repeat(12) {
            if (returnTo == null) return true
            delay(50)
        }
        returnTo = null
        return false
    }

    companion object {
        val Saver = androidx.compose.runtime.saveable.Saver<PageFocus, String>(save = { it.last }, restore = { PageFocus(it) })
    }
}

internal val LocalPageFocus = staticCompositionLocalOf<PageFocus?> { null }

/** TV: Back to this page returns the remote to this item. [key] must be its own on the page. Nothing elsewhere. */
@Composable
fun Modifier.tvRemember(key: String): Modifier {
    val page = LocalPageFocus.current ?: return this
    val focus = remember { FocusRequester() }
    LaunchedEffect(key) {
        if (page.returnTo != key) return@LaunchedEffect
        delay(50) // once it's laid out
        if (requestFirst(focus)) page.returnTo = null
    }
    return focusRequester(focus).onFocusChanged { if (it.hasFocus) page.last = key }
}
