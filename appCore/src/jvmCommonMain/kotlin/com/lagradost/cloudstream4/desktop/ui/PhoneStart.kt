package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.drop

private val startTabs = listOf(Route.Home, Route.Discover)

/** Home and Discover on a phone: two tabs to swipe between, which are the app's own two (see [Navigator]). */
@Composable
internal fun PhoneStart(store: ModelStore, route: Route, onSearchExtensions: (String) -> Unit) {
    val nav = LocalNavigator.current
    val pager = rememberTabs(startTabs.size, startTabs.indexOf(route))
    // Theirs, not the pages': after Discover comes Home again, as another page
    val lists = startTabs.map { rememberLazyListState() }
    fun tabOf(page: Int) = startTabs[page.mod(startTabs.size)]
    // Opened from elsewhere, such as the bar or Back
    LaunchedEffect(route) { if (tabOf(pager.currentPage) != route) pager.animateScrollToPage(pager.nearest(startTabs.indexOf(route), startTabs.size)) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect {
            val shown = tabOf(it)
            if (nav.tab == shown || nav.current !in startTabs) return@collect
            nav.open(shown)
            // Its first page is what was swiped to, not a title left open on it
            if (nav.current != shown) nav.open(shown)
        }
    }
    Column(Modifier.fillMaxSize()) {
        SmallTitle("Hyper Stream")
        TabNames(listOf("home", "discover"), pager)
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.Top) { page ->
            val tab = tabOf(page)
            if (tab == Route.Home) HomeScreen(store.home, lists[0]) else DiscoverScreen(store.discover, lists[1], onSearchExtensions)
        }
    }
    if (tabOf(pager.currentPage) == Route.Home) HomeMenu(store.home)
}

/** Home's extension and reload, behind the bar's three dots. */
@Composable
private fun HomeMenu(model: HomeModel) {
    val state by model.state.collectAsState()
    var choosing by remember { mutableStateOf(false) }
    if (state.providers.isEmpty()) return
    BarMenu(listOf(
        BarAction("extension: ${state.provider ?: "none chosen"}") { choosing = true },
        BarAction("reload", onClick = model::reload),
    ))
    if (choosing) PhoneListPicker("Choose an extension", state.providers, state.provider, { it }, onDismiss = { choosing = false }) { choosing = false; model.select(it) }
}

/** One of [options], over the whole screen. */
@Composable
internal fun <T> PhoneListPicker(title: String, options: List<T>, chosen: T?, name: (T) -> String, note: (T) -> String? = { null }, onDismiss: () -> Unit, onPick: (T) -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        val list = rememberLazyListState(options.indexOf(chosen).coerceAtLeast(0))
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
            SmallTitle(title, color = MaterialTheme.colorScheme.onBackground, backTo = "Close", onBack = onDismiss)
            LazyColumn(Modifier.fillMaxSize(), list) {
                items(options) { option ->
                    val touches = remember { MutableInteractionSource() }
                    val color = if (option == chosen) phoneAccent else MaterialTheme.colorScheme.onBackground
                    Column(
                        Modifier.fillMaxWidth().lean(touches).selectable(option == chosen, touches, null, role = Role.RadioButton) { onPick(option) }
                            .padding(horizontal = PhoneMargin, vertical = 10.dp),
                    ) {
                        Text(name(option), color = color, fontSize = 27.sp, lineHeight = 33.sp, fontWeight = FontWeight.Light, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        note(option)?.let { Text(it, color = phoneDim, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
    }
}

/** Choices in a line of words, on phones: the chosen one in full, the others grey. */
@Composable
internal fun <T> PhoneWords(options: List<T>, chosen: T, name: (T) -> String, modifier: Modifier = Modifier, onChoose: (T) -> Unit) {
    Row(modifier.keepsSwipes().horizontalScroll(rememberScrollState()).padding(horizontal = PhoneMargin - 8.dp)) {
        options.forEach { option ->
            Text(
                phoneName(name(option)),
                Modifier.selectable(option == chosen, interactionSource = null, indication = null, role = Role.Tab) { onChoose(option) }.padding(horizontal = 8.dp, vertical = 10.dp),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (option == chosen) 1f else 0.5f),
                fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.Light, maxLines = 1,
            )
        }
    }
}

/** Buttons side by side. On phones they go on to a second line when they don't fit, as with large text. */
@Composable
internal fun ButtonRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    if (phoneLook) FlowRow(modifier, Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), content = { content() })
    else Row(modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically, content)
}
