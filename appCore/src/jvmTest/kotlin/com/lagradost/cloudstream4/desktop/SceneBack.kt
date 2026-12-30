package com.lagradost.cloudstream4.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner

/**
 * What a real window does with Escape and a picture of one doesn't: when nothing else took the
 * key, the open menu is told to go back.
 */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
internal class SceneBack : NavigationEventDispatcherOwner {
    private class Input : NavigationEventInput() { fun back() = dispatchOnBackCompleted() }

    private val input = Input()
    override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(input) }

    @Composable
    fun Provide(content: @Composable () -> Unit) = CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides this, content = content)

    fun press(scene: ImageComposeScene, key: Key) {
        val taken = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        if (!taken && key == Key.Escape) input.back()
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
    }
}
