package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.player.MpvPlayer
import com.lagradost.cloudstream4.desktop.ui.SeekBar
import com.lagradost.cloudstream4.theme.CloudStreamTheme
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import java.io.File
import kotlin.test.Test
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat

/** Renders the seek bar with a hover thumbnail from a real video. Needs CS_VIDEO_FILE and CS_RENDER_DIR. */
class SeekBarRenderTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun rendersHoverThumbnail() = runBlocking {
        val path = System.getenv("CS_VIDEO_FILE") ?: return@runBlocking
        val dir = System.getenv("CS_RENDER_DIR")?.let(::File) ?: return@runBlocking
        val player = checkNotNull(MpvPlayer.create())
        val preview = checkNotNull(player.createPreview())
        preview.open(File(path).toPath().toUri().toString())
        val scene = ImageComposeScene(1200, 360, Density(1.5f)) {
            CloudStreamTheme(mode = CloudStreamThemeMode.Dark) {
                Box(Modifier.fillMaxSize().background(Color(0xFF202020))) {
                    SeekBar(0.1f, 5_251_264L, false, preview, {}, {}, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 150.dp))
                }
            }
        }
        var t = 0L
        fun frame() = scene.render(t).also { t += 16_000_000L }
        repeat(3) { frame() }
        scene.sendPointerEvent(PointerEventType.Enter, Offset(480f, 250f))
        scene.sendPointerEvent(PointerEventType.Move, Offset(480f, 250f))
        repeat(150) { frame(); delay(20) }
        dir.mkdirs()
        File(dir, "seekbar-preview.png").writeBytes(frame().encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
        preview.release()
        player.release()

        // Android has no frames: only the time shows above the bar
        val plain = ImageComposeScene(1200, 360, Density(1.5f)) {
            CloudStreamTheme(mode = CloudStreamThemeMode.Dark) {
                Box(Modifier.fillMaxSize().background(Color(0xFF202020))) {
                    SeekBar(0.3f, 5_251_264L, false, null, {}, {}, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 150.dp))
                }
            }
        }
        t = 0L
        fun plainFrame() = plain.render(t).also { t += 16_000_000L }
        repeat(3) { plainFrame() }
        plain.sendPointerEvent(PointerEventType.Enter, Offset(900f, 250f))
        plain.sendPointerEvent(PointerEventType.Move, Offset(900f, 250f))
        repeat(30) { plainFrame() }
        File(dir, "seekbar-time-only.png").writeBytes(plainFrame().encodeToData(EncodedImageFormat.PNG)!!.bytes)
        plain.close()
    }
}
