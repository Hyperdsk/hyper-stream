package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.lagradost.cloudstream4.desktop.DesktopToasts
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.UpdateTarget
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.update.UpdateChecker

/**
 * Says when there's a new version: asks before downloading it, and again before installing it. Not
 * over a video ([hold]); it asks once that's closed.
 */
@Composable
internal fun UpdatePrompt(hold: Boolean) {
    val offered by UpdateChecker.offered.collectAsState()
    val current by UpdateChecker.download.collectAsState()
    if (hold) return

    val download = current?.takeIf { it.popup && !it.running }
    val release = offered
    if (download != null && download.ready) {
        val target = Platform.updateTarget
        UpdateDialog(
            title = "Hyper Stream ${download.version} is ready",
            body = when {
                Platform.updatesItself -> "Restart to start using it, or keep going: it's installed when you quit." +
                    if (DownloadManager.anyActive) " Restarting pauses your downloads; resume them after." else ""
                target == UpdateTarget.Android -> "Android asks you to confirm, then closes the app to update it."
                target == UpdateTarget.LinuxFlatpak -> "It's shown in its folder. Install it with flatpak install --user."
                target.portable -> "It's shown in its folder, to unpack over the copy you use now."
                else -> "This opens its installer."
            },
            confirm = when {
                Platform.updatesItself -> "Restart now"
                target.portable -> "Show it"
                else -> "Install"
            },
            dismiss = if (Platform.updatesItself) "When I quit" else "Later",
            onConfirm = { UpdateChecker.installReady() },
            onDismiss = { UpdateChecker.dismissDownload() },
        )
    } else if (download?.error != null) {
        UpdateDialog(
            title = "Hyper Stream ${download.version} isn't installed",
            body = download.error,
            confirm = "Try again",
            dismiss = "Close",
            onConfirm = { UpdateChecker.retry() },
            onDismiss = { UpdateChecker.dismissDownload() },
        )
    } else if (release != null) {
        val size = release.asset.size / 1_000_000
        UpdateDialog(
            title = "Hyper Stream ${release.version} is available",
            body = "You have ${UpdateChecker.currentVersion}. The update${if (size > 0) " ($size MB)" else ""} downloads while you keep using the app.",
            confirm = "Update",
            dismiss = "Later",
            onConfirm = {
                UpdateChecker.dismissOffer()
                UpdateChecker.startDownload(release, popup = true)
                DesktopToasts.show("Downloading the update. You'll be asked before it's installed.")
            },
            onDismiss = { UpdateChecker.dismissOffer() },
        )
    }
}

@Composable
private fun UpdateDialog(title: String, body: String, confirm: String, dismiss: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body, if (phoneLook) Modifier.verticalScroll(rememberScrollState()) else Modifier) },
        confirmButton = {
            // Nobody asked for this dialog, so with a remote it shows where OK would go
            val focus = remember { FocusRequester() }
            if (Platform.isTv) LaunchedEffect(title) { runCatching { focus.requestFocus() } }
            TextButton(onClick = onConfirm, modifier = Modifier.focusRequester(focus)) { Text(named(confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(named(dismiss)) } },
    )
}
