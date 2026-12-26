package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.meta.DiscoverRow

/** A streaming service to browse, over a scene from something it has. */
data class ServiceTile(val row: DiscoverRow, val picture: String?)

// Dark enough for white text, one after the other so neighbours differ
private val colors = listOf(0xFF6B1A20, 0xFF164A60, 0xFF23296E, 0xFF52266E, 0xFF6B4715).map { Color(it) }

/** The streaming services side by side, or a row to swipe on phones. */
@Composable
internal fun ServiceTiles(tiles: List<ServiceTile>, topInset: Dp, onOpen: (DiscoverRow) -> Unit) {
    val tv = Platform.isTv
    Column(Modifier.fillMaxWidth().tvShowWhole(topInset).padding(top = if (tv) 10.dp else 18.dp, bottom = if (tv) 0.dp else 6.dp)) {
        ShelfTitle(named("Streaming services"))
        Spacer(Modifier.height(if (tv) 2.dp else if (phoneLook) 0.dp else 12.dp))
        // Room around them for the lift when one is pointed at, as in the rows of posters
        if (appLayout.compact) LazyRow(Modifier.keepsSwipes(), contentPadding = PaddingValues(horizontal = appLayout.gutter, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(appLayout.shelfSpacing)) {
            items(tiles, key = { it.row.id }) { Tile(it, colors[tiles.indexOf(it) % colors.size], if (phoneLook) Modifier.size(152.dp, 96.dp) else Modifier.size(144.dp, 80.dp), onOpen) }
        } else Row(Modifier.fillMaxWidth().focusRestorer().padding(horizontal = appLayout.gutter, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(appLayout.shelfSpacing)) {
            tiles.forEachIndexed { i, tile -> Tile(tile, colors[i % colors.size], Modifier.weight(1f).height(if (tv) 76.dp else 104.dp), onOpen) }
        }
    }
}

@Composable
private fun Tile(tile: ServiceTile, color: Color, modifier: Modifier, onOpen: (DiscoverRow) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier.tvLift(interaction).clip(corners(12.dp)).background(color)
            .tvRemember("service|${tile.row.id}")
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) { onOpen(tile.row) },
        contentAlignment = if (phoneLook) Alignment.BottomStart else Alignment.Center,
    ) {
        if (tile.picture != null) RemoteImage(tile.picture, null, Modifier.fillMaxSize(), placeholder = false)
        Box(Modifier.fillMaxSize().background(color.copy(alpha = 0.76f)))
        Text(
            tile.row.title, Modifier.padding(horizontal = 8.dp, vertical = if (phoneLook) 5.dp else 0.dp), color = Color.White, maxLines = 1, fontWeight = if (phoneLook) null else FontWeight.Bold,
            style = if (Platform.isTv || appLayout.compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge,
        )
    }
}
