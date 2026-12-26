package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.data.LibraryState
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.WatchType

@Composable
fun LibraryScreen() {
    val nav = LocalNavigator.current
    val library by LibraryStore.state.collectAsState()
    val unseen = rememberUnseenEpisodes()
    val types = WatchType.entries
    val historyTab = types.size
    val newTab = types.size + 1
    val calendarTab = types.size + 2
    if (phoneLook) return PhoneLibrary(unseen)
    var tab by rememberSaveable { mutableIntStateOf(if (unseen > 0) newTab else 0) }
    // As shown, left to right
    val order = listOf(newTab, calendarTab) + types.indices + historyTab

    Column(Modifier.fillMaxSize()) {
        LargeTitle("Library")
        // Tabs carry their own 16-point padding: start them so their text lines up with the title
        PrimaryScrollableTabRow(selectedTabIndex = order.indexOf(tab), edgePadding = (appLayout.gutter - 16.dp).coerceAtLeast(0.dp)) {
            Tab(selected = tab == newTab, onClick = { tab = newTab }, text = { Text(if (unseen > 0) "New episodes ($unseen)" else "New episodes") })
            Tab(selected = tab == calendarTab, onClick = { tab = calendarTab }, text = { Text("Calendar") })
            types.forEachIndexed { i, type ->
                val count = library.bookmarks.count { it.watchType == type }
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text("${type.label} ($count)") })
            }
            Tab(selected = tab == historyTab, onClick = { tab = historyTab }, text = { Text("History") })
        }

        if (tab == newTab) return@Column NewEpisodesTab()
        if (tab == calendarTab) return@Column CalendarTab()

        TitlesTab(library, types.getOrNull(tab))
    }
}

/** What's kept as [type], or what was watched. */
@Composable
private fun TitlesTab(library: LibraryState, type: WatchType?) {
    val nav = LocalNavigator.current
    val phone = phoneLook
    val items: List<PosterItem> =
        if (type == null) library.history.sortedByDescending { it.updatedAt }.distinctBy { it.apiName to it.parentUrl }.map { it.toPoster() }
        else library.bookmarks.filter { it.watchType == type }.sortedByDescending { it.updatedAt }.map { it.toPoster() }

        if (items.isEmpty()) {
            MessageBox(
                if (type == null) "Nothing watched yet" else "Nothing in ${type.label}",
                if (type == null) "What you play shows up here." else "Use the bookmark button on any title to add it here.",
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(if (appLayout.compact) 104.dp else 150.dp),
                contentPadding = PaddingValues(horizontal = appLayout.gutter, vertical = if (appLayout.compact) 12.dp else 24.dp),
                horizontalArrangement = Arrangement.spacedBy(if (phone) 8.dp else 16.dp),
                verticalArrangement = Arrangement.spacedBy(if (phone) 14.dp else 20.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(items, key = { "${it.apiName}|${it.url}" }) { item ->
                    // Cells grow to fill the row; the poster sits in the middle of its cell, so the gaps match
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        PosterCard(item, if (phone) maxWidth else if (appLayout.compact) 104.dp else 150.dp) { nav.open(Route.Details(item.apiName, item.url, item.name)) }
                    }
                }
                // How many, as the other tabs' names say elsewhere
                if (phone) item(span = { GridItemSpan(maxLineSpan) }, key = "count") { Text(if (items.size == 1) "1 title" else "${items.size} titles", color = phoneDim, style = MaterialTheme.typography.bodyMedium) }
            }
        }
}

/** The library on a phone: a tab for each list, starting with what's being watched, or with new episodes when there are some. */
@Composable
private fun PhoneLibrary(unseen: Int) {
    val library by LibraryStore.state.collectAsState()
    val lists: List<Pair<String, @Composable () -> Unit>> = buildList {
        val types = WatchType.entries.map<_, Pair<String, @Composable () -> Unit>> { type -> phoneName(type.label) to { TitlesTab(library, type) } }
        add(types.first())
        add((if (unseen > 0) "new episodes $unseen" else "new episodes") to { NewEpisodesTab() })
        add("calendar" to { CalendarTab() })
        addAll(types.drop(1))
        add("history" to { TitlesTab(library, null) })
    }
    val pager = rememberTabs(lists.size, if (unseen > 0) 1 else 0)
    Column(Modifier.fillMaxSize()) {
        SmallTitle("Library")
        TabNames(lists.map { it.first }, pager)
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.Top) { page ->
            // A page that's only a message is as high as the others, to swipe on anywhere
            Column(Modifier.fillMaxSize()) { lists[page.mod(lists.size)].second() }
        }
    }
}
