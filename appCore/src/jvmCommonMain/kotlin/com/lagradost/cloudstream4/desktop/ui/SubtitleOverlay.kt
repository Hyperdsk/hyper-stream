package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.data.AppSettings
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.player.SubtitleCue

/** Subtitle colours to choose from, by the name kept in settings. */
internal val SUBTITLE_COLORS = listOf("white" to Color.White, "yellow" to Color(0xFFFFE34D), "green" to Color(0xFF7CF29A), "cyan" to Color(0xFF7FE7FF))
internal val SUBTITLE_SIZES = listOf(70 to "Small", 100 to "Normal", 130 to "Large", 165 to "Larger", 210 to "Huge")
internal val SUBTITLE_BACKGROUNDS = listOf("outline" to "Outline", "box" to "Dark box", "solid" to "Black box")
internal val SUBTITLE_POSITIONS = listOf(4 to "Low", 10 to "Middle", 18 to "High")

/** The text with its bold, italic and underlined parts. */
internal fun styled(text: String): AnnotatedString = buildAnnotatedString {
    var bold = 0
    var italic = 0
    var underline = 0
    var at = 0
    fun add(part: String) {
        if (part.isEmpty()) return
        pushStyle(SpanStyle(
            fontWeight = if (bold > 0) FontWeight.Bold else null,
            fontStyle = if (italic > 0) FontStyle.Italic else null,
            textDecoration = if (underline > 0) TextDecoration.Underline else null,
        ))
        append(part)
        pop()
    }
    Regex("</?[biu]>").findAll(text).forEach { tag ->
        add(text.substring(at, tag.range.first).entities())
        at = tag.range.last + 1
        val step = if (tag.value.startsWith("</")) -1 else 1
        when (tag.value[tag.value.length - 2]) {
            'b' -> bold = (bold + step).coerceAtLeast(0)
            'i' -> italic = (italic + step).coerceAtLeast(0)
            'u' -> underline = (underline + step).coerceAtLeast(0)
        }
    }
    add(text.substring(at).entities())
}

private fun String.entities() = replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

/** The subtitles the app draws, over the picture. [lift]: room to leave for the controls below. */
@Composable
fun SubtitleOverlay(cues: List<SubtitleCue>, settings: AppSettings, modifier: Modifier = Modifier, lift: Dp = 0.dp) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val size = maxHeight * 0.052f * (settings.subtitleSize / 100f)
        val raised by animateDpAsState(maxOf(maxHeight * (settings.subtitlePosition / 100f), lift))
        val (top, bottom) = cues.partition { it.top }
        if (top.isNotEmpty()) SubtitleBlock(top, settings, size, Modifier.align(Alignment.TopCenter).padding(top = maxHeight * 0.05f))
        if (bottom.isNotEmpty()) SubtitleBlock(bottom, settings, size, Modifier.align(Alignment.BottomCenter).padding(bottom = raised))
    }
}

@Composable
private fun SubtitleBlock(cues: List<SubtitleCue>, settings: AppSettings, size: Dp, modifier: Modifier) {
    val color = SUBTITLE_COLORS.firstOrNull { it.first == settings.subtitleColor }?.second ?: Color.White
    val density = LocalDensity.current
    val fontSize = with(density) { size.toSp() }
    val style = TextStyle(fontSize = fontSize, lineHeight = fontSize * 1.25f, textAlign = TextAlign.Center, fontWeight = FontWeight.Medium)
    val box = when (settings.subtitleBackground) {
        "box" -> Color.Black.copy(alpha = 0.6f)
        "solid" -> Color.Black
        else -> null
    }
    Column(modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        cues.forEach { cue ->
            val text = remember(cue.text) { styled(cue.text) }
            Box(if (box != null) Modifier.background(box, RoundedCornerShape(size * 0.18f)).padding(horizontal = size * 0.35f, vertical = size * 0.08f) else Modifier) {
                if (box == null) {
                    // The outline first, then the letters on it
                    val stroke = with(density) { (size * 0.16f).toPx() }
                    Text(text, style = style.copy(color = Color.Black, drawStyle = Stroke(width = stroke, join = StrokeJoin.Round)))
                }
                Text(text, style = style.copy(color = color))
            }
        }
    }
}

/** How subtitles look, as choices: on the player's Subtitles panel and in Settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleLook(labelColor: Color) {
    val settings by SettingsStore.state.collectAsState()

    @Composable
    fun <T> Choices(title: String, options: List<Pair<T, String>>, chosen: T, onPick: (T) -> Unit) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = labelColor, modifier = Modifier.padding(top = 10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, name) -> FilterChip(selected = value == chosen, onClick = { onPick(value) }, label = { Text(name) }) }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Choices("Size", SUBTITLE_SIZES, settings.subtitleSize) { v -> SettingsStore.update { it.copy(subtitleSize = v) } }
        Choices("Color", SUBTITLE_COLORS.map { (name, _) -> name to name.replaceFirstChar { it.uppercase() } }, settings.subtitleColor) { v -> SettingsStore.update { it.copy(subtitleColor = v) } }
        Choices("Background", SUBTITLE_BACKGROUNDS, settings.subtitleBackground) { v -> SettingsStore.update { it.copy(subtitleBackground = v) } }
        Choices("Position", SUBTITLE_POSITIONS, settings.subtitlePosition) { v -> SettingsStore.update { it.copy(subtitlePosition = v) } }
    }
}

/** What the choices look like, on something like a film frame. */
@Composable
internal fun SubtitlePreview(modifier: Modifier = Modifier) {
    val settings by SettingsStore.state.collectAsState()
    Box(
        modifier.widthIn(max = 420.dp).fillMaxWidth().height(210.dp).clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF3A5068), Color(0xFFB98B5E), Color(0xFFE8D9B8)))),
    ) {
        SubtitleOverlay(listOf(SubtitleCue(0, 1, "This is how subtitles look.\n<i>Even over a bright picture.</i>")), settings)
    }
}
