package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import kotlin.math.abs
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.player.VideoFit

private val SMALLEST = 200.dp

/**
 * The video going on in a corner while the user looks around. A click on the picture opens the
 * player again; dragging its upper left corner makes it larger or smaller.
 */
@Composable
internal fun MiniPlayer(model: PlayerModel, largest: Dp, onOpen: () -> Unit, onClose: () -> Unit) {
    val player = model.player ?: return
    val playback by player.state.collectAsState()
    val ui by model.state.collectAsState()
    val saved = SettingsStore.state.collectAsState().value.miniWidth
    // While it's dragged; saved once it's let go
    var dragged by remember { mutableStateOf<Dp?>(null) }
    val usual = if (saved > 0) saved.dp else if (appLayout.compact) 220.dp else 340.dp
    val width = (dragged ?: usual).coerceIn(SMALLEST, largest.coerceAtLeast(SMALLEST))
    val shown by rememberUpdatedState(width)
    Surface(
        Modifier.width(width), shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 10.dp,
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black), contentAlignment = Alignment.Center) {
                player.Video(Modifier.fillMaxSize(), VideoFit.Fit, 1f, Offset.Zero)
                if (ui.error != null) Text("This video stopped. Open it to choose another source.", Modifier.padding(12.dp), color = Color.White, style = MaterialTheme.typography.bodySmall)
                else if (ui.current == null || playback.buffering) CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 3.dp)
                Box(Modifier.matchParentSize().semantics { contentDescription = "Open the player" }.clickable(onClick = onOpen))
                Box(
                    Modifier.align(Alignment.TopStart).size(40.dp).pointerInput(Unit) {
                        detectDragGestures(
                            onDragEnd = { SettingsStore.update { it.copy(miniWidth = shown.value.toInt()) }; dragged = null },
                            onDragCancel = { dragged = null },
                        ) { change, by ->
                            change.consume()
                            // Its other corner stays where it is, whichever way the hand goes more
                            val more = if (abs(by.x) >= abs(by.y) * 16 / 9) -by.x else -by.y * 16 / 9
                            dragged = shown + more.toDp()
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(26.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.OpenInFull, "Drag to resize", Modifier.size(14.dp).scale(scaleX = -1f, scaleY = 1f), tint = Color.White)
                    }
                }
            }
            if (playback.lengthMs > 0) Box(
                Modifier.fillMaxWidth((playback.timeMs.toFloat() / playback.lengthMs).coerceIn(0f, 1f)).height(3.dp).background(MaterialTheme.colorScheme.primary),
            )
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(model.request.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val episode = ui.episodes[ui.index]
                    if (episode.season != null || episode.episode != null) Text(
                        episode.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton({ model.touched(); player.togglePause() }) { Icon(if (playback.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playback.playing) "Pause" else "Play") }
                IconButton(onClose) { Icon(Icons.Default.Close, "Close the video") }
            }
        }
    }
}
