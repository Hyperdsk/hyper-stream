package com.lagradost.cloudstream4

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.player.PictureInPicture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Picture-in-picture on a computer: the app's window itself, small, in a corner and on top of the others. */
internal class SmallWindow(private val window: java.awt.Frame, private val state: WindowState, private val scope: CoroutineScope) : PictureInPicture.Host {
    private class Before(val placement: WindowPlacement, val size: DpSize, val position: WindowPosition)

    private var before: Before? = null
    private var job: Job? = null
    /** It has its small size: any other from here on is the user's. */
    private var placed = false

    override fun enter() {
        if (before != null) return
        val was = Before(state.placement, state.size, state.position)
        before = was
        job = scope.launch {
            if (state.isMinimized) {
                state.isMinimized = false
                // It slides back out of the Dock first, and ignores a new size until then
                delay(500)
            }
            if (was.placement != WindowPlacement.Floating) {
                state.placement = WindowPlacement.Floating
                // The Mac slides out of fullscreen for a moment, and ignores a new size until then
                delay(if (was.placement == WindowPlacement.Fullscreen) 1_200 else 200)
            }
            PictureInPicture.active.value = true
            window.minimumSize = java.awt.Dimension(240, 135)
            val screen = window.graphicsConfiguration
            val insets = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(screen)
            val area = screen.bounds
            titleBar(hidden = true)
            // As large as it was made last time, on this screen
            val settings = SettingsStore.state.value
            val width = (settings.floatWidth.takeIf { it > 0 } ?: WIDTH).coerceIn(240, area.width / 2)
            val height = (settings.floatHeight.takeIf { it > 0 } ?: HEIGHT).coerceIn(135, area.height / 2)
            state.size = DpSize(width.dp, height.dp)
            state.position = WindowPosition((area.x + area.width - insets.right - width - MARGIN).dp, (area.y + area.height - insets.bottom - height - MARGIN).dp)
            placed = true
            window.isAlwaysOnTop = true
        }
    }

    override fun leave() {
        val was = before ?: return
        before = null
        job?.cancel()
        if (placed) SettingsStore.update { it.copy(floatWidth = state.size.width.value.toInt(), floatHeight = state.size.height.value.toInt()) }
        placed = false
        PictureInPicture.active.value = false
        window.isAlwaysOnTop = false
        titleBar(hidden = false)
        if (was.placement == WindowPlacement.Floating) {
            state.size = was.size
            state.position = was.position
        } else {
            state.placement = was.placement
        }
        window.minimumSize = NORMAL_MINIMUM
    }

    /** On a Mac the picture goes under the title bar, which stays to drag the window by. */
    private fun titleBar(hidden: Boolean) {
        val root = (window as? javax.swing.JFrame)?.rootPane ?: return
        root.putClientProperty("apple.awt.fullWindowContent", hidden)
        root.putClientProperty("apple.awt.transparentTitleBar", hidden)
        root.putClientProperty("apple.awt.windowTitleVisible", !hidden)
    }

    companion object {
        val NORMAL_MINIMUM = java.awt.Dimension(900, 600)
        private const val WIDTH = 480
        private const val HEIGHT = 270
        private const val MARGIN = 20
    }
}
