package com.lagradost.cloudstream4.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import com.lagradost.cloudstream4.desktop.player.MpvPlayer
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

/** Seek bar thumbnails from the real player, of its own clip or CS_VIDEO_FILE (an hour or longer). */
class SeekPreviewTest {
    @Test
    fun grabsDifferentFramesForDifferentTimes() = runBlocking {
        val own = System.getenv("CS_VIDEO_FILE")
        val path = own ?: TestClip.copy().path
        val times = if (own != null) listOf(60L, 900L, 2400L) else listOf(2L, 8L, 17L)
        val out = System.getenv("CS_RENDER_DIR")?.let(::File)
        val player = checkNotNull(MpvPlayer.create())
        val preview = assertNotNull(player.createPreview())
        try {
            preview.open(File(path).toPath().toUri().toString())
            val frames = mutableListOf<ImageBitmap>()
            for (seconds in times) {
                val started = System.currentTimeMillis()
                preview.request(seconds * 1000)
                val frame = withTimeoutOrNull(8_000) {
                    while (preview.thumbnail == null || preview.thumbnail in frames) delay(20)
                    preview.thumbnail
                }
                assertNotNull(frame, "no thumbnail for ${seconds}s")
                println("Thumbnail at ${seconds}s: ${frame.width}x${frame.height} in ${System.currentTimeMillis() - started} ms")
                frames += frame
                out?.let { dir ->
                    dir.mkdirs()
                    val bytes = Image.makeFromBitmap(frame.asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes
                    File(dir, "thumb-$seconds.png").writeBytes(bytes)
                }
            }
            // Cached: asking again is immediate
            preview.request(times[0] * 1000)
            assertTrue(preview.thumbnail === frames[0], "cached frame not reused")
        } finally {
            preview.release()
            player.release()
        }
    }
}
