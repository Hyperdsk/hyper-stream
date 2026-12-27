package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.data.SettingsStore

/** How the lists of sources are sorted, on the title's page and in the player. What plays by itself doesn't change. */
enum class SourceSort(val id: String, val label: String) {
    /** By the user's preferences: quality and servers. */
    Default("default", "Default"),
    Largest("largest", "Largest"),
    Smallest("smallest", "Smallest");

    /** Sources that don't say how big they are go last either way. */
    fun <T> sort(sources: List<T>, info: (T) -> SourceInfo): List<T> {
        if (this == Default) return sources
        val (known, unknown) = sources.partition { info(it).sizeBytes != null }
        val bySize = if (this == Largest) known.sortedByDescending { info(it).sizeBytes } else known.sortedBy { info(it).sizeBytes }
        return bySize + unknown
    }

    companion object {
        /** The chosen order; the default one when none of the sources says its size. */
        fun of(id: String, sources: List<SourceInfo>): SourceSort =
            if (canSort(sources)) entries.firstOrNull { it.id == id } ?: Default else Default

        fun canSort(sources: List<SourceInfo>): Boolean = sources.size > 1 && sources.any { it.sizeBytes != null }
    }
}

/** "Size: Default, Largest, Smallest". Both lists share the choice, and it's kept. */
@Composable
fun SourceSortChips(sort: SourceSort, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    // Left and right stay in the row: past its ends a remote would jump to a button above or below
    val row = modifier
        .focusProperties {
            onExit = { if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) cancelFocusChange() }
        }
        .focusGroup()
        // Scrolls sideways where it doesn't fit, as with large text
        .horizontalScroll(rememberScrollState())
    Row(row, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Size", style = MaterialTheme.typography.labelMedium, color = color.copy(alpha = 0.6f))
        SourceSort.entries.forEach { s ->
            FilterChip(
                selected = s == sort,
                onClick = { SettingsStore.update { it.copy(sourceSort = s.id) } },
                label = { Text(s.label, style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                colors = FilterChipDefaults.filterChipColors(labelColor = color),
            )
        }
    }
}

/** Another order starts from its top; a list otherwise stays with the row it was showing. */
@Composable
internal fun ScrollToTopOnChange(sort: SourceSort, list: LazyListState) {
    var shown by remember { mutableStateOf(sort) }
    LaunchedEffect(sort) {
        if (shown == sort) return@LaunchedEffect
        shown = sort
        list.scrollToItem(0)
    }
}
