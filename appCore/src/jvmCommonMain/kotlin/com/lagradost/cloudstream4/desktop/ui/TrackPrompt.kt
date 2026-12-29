package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.DesktopToasts
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.download.DownloadTracks
import com.lagradost.cloudstream4.desktop.download.TrackChoice

/** Asks which audio and subtitles a download should have, when Settings says to ask. Not over a video ([hold]). */
@Composable
internal fun TrackPrompt(hold: Boolean) {
    val questions by DownloadTracks.questions.collectAsState()
    val question = questions.firstOrNull()?.takeIf { !hold } ?: return
    key(question) {
        var audio by remember { mutableStateOf(question.suggested.audio) }
        var subtitles by remember { mutableStateOf(question.suggested.subtitles) }
        var forAll by remember { mutableStateOf(question.others > 0) }
        fun Set<String>.toggled(name: String) = if (name in this) this - name else this + name
        AlertDialog(
            onDismissRequest = {
                DownloadManager.pause(question.id)
                DesktopToasts.show("Download paused. Resume it from Downloads to choose its tracks.")
            },
            title = {
                Column {
                    Text("Choose audio and subtitles")
                    Text(question.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            text = {
                LazyColumn(Modifier.fillMaxWidth().widthIn(max = 440.dp).heightIn(max = 440.dp)) {
                    if (question.audio.isNotEmpty()) item { Heading("Audio") }
                    itemsIndexed(question.audio) { i, name -> Choice(name, name in audio, Modifier.tvStartHere(i == 0)) { audio = audio.toggled(name) } }
                    if (question.subtitles.isNotEmpty()) item { Heading("Subtitles") }
                    itemsIndexed(question.subtitles) { i, name ->
                        Choice(name, name in subtitles, Modifier.tvStartHere(i == 0 && question.audio.isEmpty())) { subtitles = subtitles.toggled(name) }
                    }
                    if (question.others > 0) item {
                        Choice("Same for the other ${question.others} waiting", forAll, Modifier.padding(top = 12.dp)) { forAll = !forAll }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    // A video without any sound is never what's wanted
                    enabled = question.audio.isEmpty() || audio.isNotEmpty(),
                    onClick = { DownloadTracks.answer(question, TrackChoice(audio, subtitles, forAll)) },
                ) { Text("Download") }
            },
            dismissButton = { TextButton(onClick = { DownloadManager.pause(question.id) }) { Text("Pause") } },
        )
    }
}

@Composable
private fun Heading(text: String) =
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))

@Composable
private fun Choice(text: String, checked: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null)
        Text(text, Modifier.padding(start = 12.dp), color = MaterialTheme.colorScheme.onSurface)
    }
}
