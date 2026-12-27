package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp

/** Hue (0-360), saturation and brightness (0-1) of an opaque color. */
internal fun Color.toHsv(): FloatArray {
    val max = maxOf(red, green, blue)
    val min = minOf(red, green, blue)
    val d = max - min
    val h = when {
        d == 0f -> 0f
        max == red -> 60f * (((green - blue) / d) % 6f)
        max == green -> 60f * ((blue - red) / d + 2f)
        else -> 60f * ((red - green) / d + 4f)
    }.let { if (it < 0f) it + 360f else it }
    return floatArrayOf(h, if (max == 0f) 0f else d / max, max)
}

/** "#RRGGBB" for [color]. */
internal fun Color.toHex(): String = "#%06X".format(toArgb() and 0xFFFFFF)

/** A color from "#RRGGBB" or "RRGGBB"; null for anything else. */
internal fun parseHex(text: String): Color? =
    text.trim().removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

/** Hue, saturation and brightness sliders with a preview and a hex field. */
@Composable
fun ColorPicker(color: Color, onChange: (Color) -> Unit) {
    // Kept apart from [color] so dragging saturation to 0 doesn't lose the hue
    var hsv by remember { mutableStateOf(color.toHsv()) }
    var hex by remember { mutableStateOf(color.toHex()) }
    fun set(h: Float = hsv[0], s: Float = hsv[1], v: Float = hsv[2]) {
        hsv = floatArrayOf(h, s, v)
        val c = Color.hsv(h.coerceIn(0f, 360f), s, v)
        hex = c.toHex()
        onChange(c)
    }
    Column(Modifier.widthIn(max = 420.dp).padding(top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.size(48.dp).background(Color.hsv(hsv[0], hsv[1], hsv[2]), RoundedCornerShape(12.dp)))
            Spacer(Modifier.width(16.dp))
            OutlinedTextField(
                hex,
                { text ->
                    hex = text.take(7)
                    parseHex(text)?.let { c -> hsv = c.toHsv(); onChange(c) }
                },
                label = { Text("Hex") },
                singleLine = true,
                isError = parseHex(hex) == null,
                modifier = Modifier.width(160.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Channel("Hue", Brush.horizontalGradient((0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) }), hsv[0] / 360f) { set(h = it * 360f) }
        Channel("Saturation", Brush.horizontalGradient(listOf(Color.hsv(hsv[0], 0f, hsv[2]), Color.hsv(hsv[0], 1f, hsv[2]))), hsv[1]) { set(s = it) }
        Channel("Brightness", Brush.horizontalGradient(listOf(Color.Black, Color.hsv(hsv[0], hsv[1], 1f))), hsv[2]) { set(v = it) }
    }
}

@Composable
private fun Channel(name: String, track: Brush, value: Float, onChange: (Float) -> Unit) {
    Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
    // The gradient shows what each position gives; the slider sits on it
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.Center) {
        Spacer(Modifier.fillMaxWidth().height(8.dp).background(track, CircleShape))
        Slider(value, onChange, Modifier.fillMaxWidth().height(28.dp))
    }
}
