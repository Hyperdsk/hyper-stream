package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream4.desktop.DesktopToasts
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.update.UpdateChecker

/**
 * Where the app updates itself: asks before downloading a new version, and again before restarting
 * into it. Not over a video ([hold]); it asks once that's closed.
 */
@Composable
internal fun UpdatePrompt(hold: Boolean) {
    val offered by UpdateChecker.offered.collectAsState()
    val download by UpdateChecker.download.collectAsState()
    var later by remember { mutableStateOf<String?>(null) }
    if (hold) return

    val done = download?.takeIf { it.ready }
    val release = offered
    if (done != null && done.version != later) {
        AlertDialog(
            onDismissRequest = { later = done.version },
            title = { Text("Hyper Stream ${done.version} is ready") },
            text = {
                Text(
                    "Restart to start using it, or keep going: it's installed when you quit." +
                        if (DownloadManager.anyActive) " Restarting pauses your downloads; resume them after." else ""
                )
            },
            confirmButton = { TextButton(onClick = { Platform.restartToUpdate() }) { Text("Restart now") } },
            dismissButton = { TextButton(onClick = { later = done.version }) { Text("When I quit") } },
        )
    } else if (release != null) {
        val size = release.asset.size / 1_000_000
        AlertDialog(
            onDismissRequest = { UpdateChecker.dismissOffer() },
            title = { Text("Hyper Stream ${release.version} is available") },
            text = {
                Text("You have ${UpdateChecker.currentVersion}. The update${if (size > 0) " ($size MB)" else ""} downloads while you keep using the app.")
            },
            confirmButton = {
                TextButton(onClick = {
                    UpdateChecker.dismissOffer()
                    UpdateChecker.startDownload(release)
                    DesktopToasts.show("Downloading the update. You'll be asked before the app restarts.")
                }) { Text("Update") }
            },
            dismissButton = { TextButton(onClick = { UpdateChecker.dismissOffer() }) { Text("Later") } },
        )
    }
}
