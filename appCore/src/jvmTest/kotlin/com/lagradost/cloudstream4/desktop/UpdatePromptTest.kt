package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.lagradost.cloudstream4.desktop.ui.UpdatePrompt
import com.lagradost.cloudstream4.desktop.update.UpdateAsset
import com.lagradost.cloudstream4.desktop.update.UpdateChecker
import com.lagradost.cloudstream4.desktop.update.UpdateRelease
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The questions the app asks before it downloads an update, and before it restarts into it. */
class UpdatePromptTest {
    private fun release(version: String) = UpdateRelease(
        version, "v$version", "Hyper Stream $version", "", "",
        // No checksum, so it's refused before anything is downloaded
        UpdateAsset("HyperStream-$version-macos-apple-silicon.zip", "https://github.com/Hyperdsk/hyper-stream/releases/download/v$version/a.zip", 147_113_624, null),
    )

    private var hold by mutableStateOf(false)

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test
    fun asksBeforeDownloadingAndBeforeRestarting() = runBlocking<Unit> {
        val scene = ImageComposeScene(1280, 820, Density(2f), coroutineContext = coroutineContext) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                Surface(Modifier.fillMaxSize()) { UpdatePrompt(hold) }
            }
        }
        suspend fun settle() = repeat(40) { scene.render(System.nanoTime()); delay(16) }
        fun picture() = scene.render(System.nanoTime()).encodeToData(EncodedImageFormat.PNG)!!.bytes
        fun save(name: String) = System.getenv("CS_RENDER_DIR")?.let(::File)?.let {
            it.mkdirs()
            File(it, "$name.png").writeBytes(picture())
        }
        suspend fun click(x: Float, y: Float) {
            for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) {
                scene.sendPointerEvent(type, Offset(x, y), button = if (type == PointerEventType.Move) null else PointerButton.Primary)
                scene.render(System.nanoTime())
            }
            settle()
        }
        try {
            // Other tests may have left some
            UpdateChecker.dismissOffer()
            UpdateChecker.dismissDownload()
            settle()
            val nothing = picture()
            fun asking() = !picture().contentEquals(nothing)

            // Over a video it waits
            hold = true
            UpdateChecker.offer(release("9.0.2"))
            settle()
            assertFalse(asking())
            hold = false
            settle()
            assertTrue(asking())
            save("update-available")

            // Later: not again for this version while the app is open
            click(679f, 575f)
            assertNull(UpdateChecker.offered.value)
            assertFalse(asking())
            UpdateChecker.offer(release("9.0.2"))
            settle()
            assertFalse(asking())

            // Update starts the download, and a failure says why
            UpdateChecker.offer(release("9.0.3"))
            settle()
            click(834f, 575f)
            assertNull(UpdateChecker.offered.value)
            assertEquals("9.0.3", UpdateChecker.download.value?.version)
            assertTrue("checksum" in UpdateChecker.download.value?.error.orEmpty())
            assertTrue(asking())
            save("update-failed")
            UpdateChecker.dismissDownload()
            settle()
            assertFalse(asking())
            assertTrue("checksum" in UpdateChecker.download.value?.error.orEmpty(), "kept for the Updates page")

            // Downloaded and checked: it asks again before the installer opens
            UpdateChecker.showReady(release("9.0.3"))
            hold = true
            settle()
            assertFalse(asking(), "not over a video")
            hold = false
            settle()
            assertTrue(asking())
            save("update-ready")
            UpdateChecker.dismissDownload()
            settle()
            assertFalse(asking())
            assertTrue(UpdateChecker.download.value!!.ready, "still there on the Updates page")
            UpdateChecker.installReady()
            assertTrue(UpdateChecker.download.value!!.installing)
        } finally {
            // Left open, a failed check would wait for it forever
            scene.close()
        }
    }
}
