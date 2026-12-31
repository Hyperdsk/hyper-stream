package com.lagradost.cloudstream4

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.lagradost.cloudstream4.compose.LocalFocusOutlineDefault
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.player.MpvPlayer
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import com.lagradost.cloudstream4.desktop.ui.CloudStreamApp
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LocalFullscreen
import com.lagradost.cloudstream4.desktop.ui.WindowFullscreen
import com.lagradost.cloudstream4.desktop.ui.ModelStore
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.desktop.ui.rememberNavigator

fun main() {
    // Name in the macOS menu bar and Dock
    System.setProperty("apple.awt.application.name", "Hyper Stream")
    System.setProperty("apple.laf.useScreenMenuBar", "true")

    // Dock icon when run with ./gradlew run (the packaged .app uses its icns)
    runCatching {
        val image = javax.imageio.ImageIO.read(Thread.currentThread().contextClassLoader.getResource("app-icon.png"))
        if (java.awt.Taskbar.isTaskbarSupported() && java.awt.Taskbar.getTaskbar().isSupported(java.awt.Taskbar.Feature.ICON_IMAGE)) {
            java.awt.Taskbar.getTaskbar().iconImage = image
        }
    }

    ExtensionManager.start()
    // Optional sync across devices; does nothing until signed in under Settings
    com.lagradost.cloudstream4.desktop.sync.SyncManager.start()
    com.lagradost.cloudstream4.desktop.trackers.Trackers.start()
    val player = MpvPlayer.create()
    com.lagradost.cloudstream4.desktop.shows.ShowTracker.notifier = com.lagradost.cloudstream4.desktop.DesktopNotifications
    // The keyboard's media keys, AirPods, Control Center
    com.lagradost.cloudstream4.desktop.player.MediaControls.host =
        runCatching { com.lagradost.cloudstream4.desktop.player.DesktopMediaControls.create() }.getOrNull()

    application {
        val windowState = rememberWindowState(size = DpSize(1280.dp, 820.dp))
        val appIcon = remember {
            androidx.compose.ui.graphics.painter.BitmapPainter(
                javax.imageio.ImageIO.read(Thread.currentThread().contextClassLoader.getResource("app-icon.png")).toComposeImageBitmap()
            )
        }
        val nav = rememberNavigator()
        val store = remember { ModelStore() }
        var confirmQuit by remember { mutableStateOf(false) }
        fun quit() {
            // The player's model saves its progress and Continue watching picture as it closes:
            // before the player goes, or up to 5 seconds of watching were lost on quit
            runCatching { store.disposeAll() }
            player?.release()
            // Watch progress saved in the background a moment ago, not lost on the way out
            com.lagradost.cloudstream4.desktop.data.JsonFile.flushAll()
            exitApplication()
        }

        // Restarting into an update: the user has already said yes, downloads included
        androidx.compose.runtime.LaunchedEffect(Unit) {
            com.lagradost.cloudstream4.desktop.update.MacUpdate.quitRequests.collect {
                DownloadManager.pauseEverything()
                quit()
            }
        }

        Window(
            onCloseRequest = {
                // Closing stops downloads (they continue, paused, next time): say so first
                if (DownloadManager.anyActive) confirmQuit = true else quit()
            },
            title = "Hyper Stream",
            icon = appIcon,
            state = windowState,
        ) {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            androidx.compose.runtime.DisposableEffect(window) {
                window.minimumSize = SmallWindow.NORMAL_MINIMUM
                com.lagradost.cloudstream4.desktop.player.PictureInPicture.host = SmallWindow(window, windowState, scope)
                onDispose { com.lagradost.cloudstream4.desktop.player.PictureInPicture.host = null }
            }
            // Minimized while a video plays: it goes on in the small window. Minimizing that one really does
            androidx.compose.runtime.LaunchedEffect(windowState.isMinimized) {
                val pip = com.lagradost.cloudstream4.desktop.player.PictureInPicture
                if (!windowState.isMinimized || pip.active.value || !SettingsStore.state.value.floatWhenMinimized) return@LaunchedEffect
                if (!nav.hasVideo || player?.state?.value?.playing != true) return@LaunchedEffect
                pip.host?.enter()
            }
            // Cmd on a Mac; Windows and Linux use Ctrl (their Meta key is the Windows/Super key, taken by the system)
            fun shortcut(key: Key) = if (Platform.isMac) KeyShortcut(key, meta = true) else KeyShortcut(key, ctrl = true)
            MenuBar {
                Menu("Go") {
                    Item("Home", shortcut = shortcut(Key.One)) { nav.open(Route.Home) }
                    Item("Discover", shortcut = shortcut(Key.D)) { nav.open(Route.Discover) }
                    Item("Search", shortcut = shortcut(Key.F)) { nav.open(Route.Search) }
                    Item("Library", shortcut = shortcut(Key.Two)) { nav.open(Route.Library) }
                    Item("Downloads", shortcut = shortcut(Key.Three)) { nav.open(Route.Downloads) }
                    Item("Extensions", shortcut = shortcut(Key.Four)) { nav.open(Route.Extensions) }
                    Item("Settings", shortcut = shortcut(Key.Comma)) { nav.open(Route.Settings) }
                    Separator()
                    Item("Back", shortcut = shortcut(Key.LeftBracket)) { nav.back() }
                }
            }

            val settings by SettingsStore.state.collectAsState()
            HyperStreamTheme(mode = settings.themeMode, primaryColor = settings.primaryColor, customAccent = settings.customAccent) {
                CompositionLocalProvider(
                    LocalFocusOutlineDefault provides false,
                    LocalFullscreen provides remember(windowState) { WindowFullscreen(windowState) },
                ) {
                    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                        CloudStreamApp(nav, store, player)
                        if (confirmQuit) {
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { confirmQuit = false },
                                title = { Text("Downloads are still running") },
                                text = { Text("Quitting pauses them. They go on from where they stopped when you resume them.") },
                                confirmButton = { TextButton(onClick = { DownloadManager.pauseEverything(); quit() }) { Text("Quit") } },
                                dismissButton = { TextButton(onClick = { confirmQuit = false }) { Text("Keep downloading") } },
                            )
                        }
                    }
                }
            }
        }
    }
}
