package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/*
 * Material's controls, square and flat in the phone's look and unchanged elsewhere. They have
 * Material's names, and this package's files use them by not importing Material's own.
 */

/** Set in a phone's dialog, whose text buttons are boxes side by side. */
private val LocalBoxedButtons = staticCompositionLocalOf { false }

@Composable
internal fun Button(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit,
) {
    if (!phoneLook) androidx.compose.material3.Button(onClick, modifier, enabled, contentPadding = contentPadding, content = content)
    else androidx.compose.material3.Button(onClick, if (LocalBoxedButtons.current) modifier.fillMaxWidth() else modifier, enabled, RectangleShape, elevation = null, contentPadding = contentPadding, content = content)
}

@Composable
internal fun OutlinedButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit,
) {
    if (!phoneLook) return androidx.compose.material3.OutlinedButton(onClick, modifier, enabled, contentPadding = contentPadding, content = content)
    val line = MaterialTheme.colorScheme.onBackground
    androidx.compose.material3.OutlinedButton(
        onClick, modifier, enabled, RectangleShape, ButtonDefaults.outlinedButtonColors(contentColor = line),
        border = BorderStroke(2.dp, if (enabled) line else line.copy(alpha = 0.3f)), contentPadding = contentPadding, content = content,
    )
}

@Composable
internal fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    when {
        !phoneLook -> androidx.compose.material3.TextButton(onClick, modifier, enabled, content = content)
        LocalBoxedButtons.current -> OutlinedButton(onClick, modifier.fillMaxWidth(), enabled, PaddingValues(horizontal = 12.dp, vertical = 8.dp), content)
        else -> androidx.compose.material3.TextButton(onClick, modifier, enabled, RectangleShape, ButtonDefaults.textButtonColors(contentColor = phoneAccent), content = content)
    }
}

/** A menu. No shadow on phones. */
@Composable
internal fun DropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (!phoneLook) androidx.compose.material3.DropdownMenu(expanded, onDismissRequest, modifier, content = content)
    else androidx.compose.material3.DropdownMenu(
        expanded, onDismissRequest, modifier, shape = RectangleShape, containerColor = phoneChrome, tonalElevation = 0.dp, shadowElevation = 0.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onBackground.copy(alpha = 0.35f)), content = content,
    )
}

/** A dialog. On phones a band across the top of the screen, its buttons side by side. */
@Composable
internal fun AlertDialog(
    onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null, title: @Composable (() -> Unit)? = null, text: @Composable (() -> Unit)? = null,
) {
    if (!phoneLook) return androidx.compose.material3.AlertDialog(onDismissRequest, confirmButton, modifier, dismissButton, title = title, text = text)
    PhoneDialog(onDismissRequest, modifier) {
        if (title != null) {
            CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.headlineSmall, content = title)
            Spacer(Modifier.height(12.dp))
        }
        if (text != null) Box(Modifier.weight(1f, fill = false)) { CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodyLarge, content = text) }
        CompositionLocalProvider(LocalBoxedButtons provides true) {
            // One above the other when large text needs the width
            if (LocalDensity.current.fontScale > 1.3f) Column(Modifier.fillMaxWidth().padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                confirmButton()
                dismissButton?.invoke()
            } else Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) { confirmButton() }
                Box(Modifier.weight(1f)) { dismissButton?.invoke() }
            }
        }
    }
}

/** A phone's dialog: a band across the top. A touch outside it closes it. */
@Composable
internal fun PhoneDialog(onDismissRequest: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClickLabel = "Close", onClick = onDismissRequest)) {
            androidx.compose.material3.Surface(color = phoneChrome, contentColor = MaterialTheme.colorScheme.onBackground, shape = RectangleShape) {
                Column(
                    // Touches between its controls are not outside it
                    modifier.fillMaxWidth().clickable(interactionSource = null, indication = null) {}.semantics { paneTitle = "Dialog" }
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                        .padding(horizontal = PhoneMargin, vertical = 18.dp),
                    content = content,
                )
            }
        }
    }
}

/** Something under way, for as long as it takes. On phones five dots that run across. */
@Composable
internal fun LinearProgressIndicator(modifier: Modifier = Modifier) {
    if (!phoneLook) return androidx.compose.material3.LinearProgressIndicator(modifier)
    val color = phoneAccent
    val time by rememberInfiniteTransition().animateFloat(0f, 1f, infiniteRepeatable(tween(2_600, easing = LinearEasing), RepeatMode.Restart))
    Box(
        modifier.height(4.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }.drawBehind {
            val dot = 4.dp.toPx()
            for (i in 0 until 5) {
                val t = (time * 1.35f - i * 0.055f)
                if (t !in 0f..1f) continue
                // Quick to the middle, slow across it, and quick away
                val u = t * 2f - 1f
                val x = 0.5f + 0.5f * (0.25f * u + 0.75f * u * u * u)
                drawRect(color, Offset((size.width - dot) * x, (size.height - dot) / 2), Size(dot, dot))
            }
        },
    )
}

/** How far something is. Flat and square-ended on phones. */
@Composable
internal fun LinearProgressIndicator(progress: () -> Float, modifier: Modifier = Modifier, trackColor: Color = Color.Unspecified) {
    if (!phoneLook) {
        if (trackColor == Color.Unspecified) androidx.compose.material3.LinearProgressIndicator(progress, modifier)
        else androidx.compose.material3.LinearProgressIndicator(progress, modifier, trackColor = trackColor)
        return
    }
    val color = MaterialTheme.colorScheme.primary
    val track = if (trackColor == Color.Unspecified) MaterialTheme.colorScheme.onBackground.copy(alpha = 0.25f) else trackColor
    Box(
        modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress().coerceIn(0f, 1f), 0f..1f) }.background(track)
            .drawBehind { drawRect(color, size = size.copy(width = size.width * progress().coerceIn(0f, 1f))) },
    )
}
