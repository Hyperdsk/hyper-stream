package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.cast.CastDevice
import com.lagradost.cloudstream4.desktop.cast.CastDevices
import com.lagradost.cloudstream4.desktop.cast.CastEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

/** The player as it can cast; null where there's none. */
val LocalCast = staticCompositionLocalOf<CastEngine?> { null }

/** Sends the video to a TV, or shows where it is. */
@Composable
internal fun CastButton(cast: CastEngine, inRoom: Boolean) {
    val casting by cast.casting.collectAsState()
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        if (casting?.connected == false) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
        else Icon(if (casting == null) Icons.Default.Cast else Icons.Default.CastConnected, if (casting == null) "Play on a TV" else "Playing on ${casting?.device?.name}", tint = Color.White)
    }
    if (open) CastDialog(cast, inRoom) { open = false }
}

/** In the top bar, to choose the TV before there's a video. */
@Composable
internal fun CastTopButton() {
    val cast = LocalCast.current ?: return
    if (com.lagradost.cloudstream4.desktop.Platform.isTv) return
    val casting by cast.casting.collectAsState()
    var open by remember { mutableStateOf(false) }
    TopTab(null, if (casting == null) Icons.Default.Cast else Icons.Default.CastConnected, if (casting == null) "Play on a TV" else "Casting to ${casting?.device?.name}", selected = casting != null) { open = true }
    if (open) CastDialog(cast, LocalTogether.current.state.collectAsState().value.joined) { open = false }
}

/** The same for phones, with Home's chips. */
@Composable
internal fun CastChip() {
    val cast = LocalCast.current ?: return
    val casting by cast.casting.collectAsState()
    var open by remember { mutableStateOf(false) }
    androidx.compose.material3.AssistChip(
        onClick = { open = true }, label = { Text(casting?.device?.name ?: "Cast") },
        leadingIcon = { Icon(if (casting == null) Icons.Default.Cast else Icons.Default.CastConnected, null, Modifier.size(18.dp)) },
    )
    if (open) CastDialog(cast, LocalTogether.current.state.collectAsState().value.joined) { open = false }
}

@Composable
internal fun CastDialog(cast: CastEngine, inRoom: Boolean, search: Flow<CastDevice> = remember { CastDevices.search() }, onClose: () -> Unit) {
    val casting by cast.casting.collectAsState()
    val to = casting
    if (to != null) return AlertDialog(
        onDismissRequest = onClose,
        title = { Text(to.device.name) },
        text = { Text((if (to.connected) "What you play goes to this TV, until you stop casting. " else "Connecting. ") + "Keep the app running: the video goes through it.") },
        confirmButton = { TextButton({ cast.disconnect(); onClose() }) { Text("Stop casting") } },
        dismissButton = { TextButton(onClose) { Text("Close") } },
    )
    val found = remember { mutableStateListOf<CastDevice>() }
    var waited by remember { mutableStateOf(false) }
    // A TV can answer both ways: its Chromecast plays more
    if (!inRoom) LaunchedEffect(Unit) {
        search.collect { d ->
            val same = found.indexOfFirst { it.address == d.address && (it.name == d.name || it::class != d::class) }
            if (same < 0) found += d else if (d is CastDevice.Chromecast && found[same] !is CastDevice.Chromecast) found[same] = d
        }
    }
    LaunchedEffect(Unit) { delay(8_000); waited = true }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Play on a TV") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (inRoom) Text("A room's video plays on each person's own device. Leave the room to play it on a TV.")
                else {
                    found.forEach { device ->
                        ListItem(
                            headlineContent = { Text(device.name) },
                            supportingContent = { Text(if (device is CastDevice.Chromecast) "Google Cast" else "Smart TV") },
                            leadingContent = { Icon(Icons.Default.Tv, null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { cast.cast(device); onClose() },
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Looking for Chromecasts and smart TVs", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (waited && found.isEmpty()) Text(
                        "Nothing found yet. The TV has to be on, and on the same Wi-Fi as this device. A VPN can hide it.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
}
