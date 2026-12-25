package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.trackers.AniList
import com.lagradost.cloudstream4.desktop.trackers.MyAnimeList
import com.lagradost.cloudstream4.desktop.trackers.Tracker
import com.lagradost.cloudstream4.desktop.trackers.TrackerAccount
import com.lagradost.cloudstream4.desktop.trackers.Trackers
import com.lagradost.cloudstream4.desktop.trackers.Trakt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Settings > Trackers. */
@Composable
internal fun TrackerSettings() {
    val ui by Trackers.ui.collectAsState()
    var connecting by remember { mutableStateOf<Tracker?>(null) }
    Text(
        "What you watch to the end, or mark as watched, is marked there too. Marking it unwatched here doesn't change it there. Each profile connects its own accounts.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Trackers.all.filter { it.available }.forEach { tracker ->
        Spacer(Modifier.height(18.dp))
        val on = tracker.name in ui.connected
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(tracker.name, style = MaterialTheme.typography.titleMedium)
                val error = ui.errors[tracker.name]
                Text(
                    error ?: if (on) ui.connected[tracker.name]?.let { "Connected as $it" } ?: "Connected" else if (tracker.animeOnly) "Anime" else "Films and shows",
                    style = MaterialTheme.typography.bodySmall, color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (on) OutlinedButton(shape = settingsButtonShape, onClick = { Trackers.disconnect(tracker) }) { Text("Disconnect") }
            else if (connecting != tracker) Button(shape = settingsButtonShape, onClick = { connecting = tracker }) { Text("Connect") }
            else OutlinedButton(shape = settingsButtonShape, onClick = { connecting = null }) { Text("Cancel") }
        }
        if (connecting == tracker && !on) {
            val done: (TrackerAccount) -> Unit = { Trackers.connect(tracker, it); connecting = null }
            when (tracker) {
                Trakt -> TraktCode(done)
                AniList -> PasteBack(
                    { AniList.page }, "Allow Hyper Stream on AniList's page, then copy the code it shows and paste it here.", "Code",
                ) { done(AniList.connect(it)) }
                MyAnimeList -> {
                    val attempt = remember { MyAnimeList.Attempt() }
                    PasteBack(
                        { attempt.page }, "Allow Hyper Stream on MyAnimeList's page. It then goes to a page that doesn't open: copy that page's address and paste it here.", "Address",
                    ) { done(MyAnimeList.connect(attempt, it)) }
                }
            }
        }
    }
    if (ui.waiting > 0) Text("${ui.waiting} waiting to be sent", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
}

@Composable
private fun TraktCode(onDone: (TrackerAccount) -> Unit) {
    var code by remember { mutableStateOf<Trakt.Code?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            val asked = Trakt.code()
            code = asked
            onDone(Trakt.await(asked))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            code = null
            error = e.message ?: "Couldn't reach Trakt."
        }
    }
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        error?.let { return@Column Text(it, color = MaterialTheme.colorScheme.error) }
        val shown = code ?: return@Column Text("Asking Trakt for a code…")
        Text("On your phone or computer, open ${shown.page.removePrefix("https://")} and enter this code:")
        Text(shown.user, fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
        if (!Platform.isTv) OutlinedButton(shape = settingsButtonShape, onClick = { Platform.openUrl(shown.page) }) { Text("Open Trakt") }
    }
}

@Composable
private fun PasteBack(page: () -> String, help: String, label: String, connect: suspend (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var pasted by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(top = 12.dp).widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Typing a code hundreds of letters long with a remote isn't possible
        if (Platform.isTv) return@Column Text("This one can only be connected on a phone or computer.")
        Text(help)
        OutlinedButton(shape = settingsButtonShape, onClick = { Platform.openUrl(page()) }) { Text("Open the page") }
        OutlinedTextField(pasted, { pasted = it; error = null }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, isError = error != null, supportingText = error?.let { { Text(it) } })
        Button(enabled = pasted.isNotBlank() && !busy, onClick = {
            busy = true
            scope.launch {
                try {
                    connect(pasted)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.message ?: "That didn't work."
                } finally {
                    busy = false
                }
            }
        }) { Text(if (busy) "Connecting…" else "Connect") }
    }
}
