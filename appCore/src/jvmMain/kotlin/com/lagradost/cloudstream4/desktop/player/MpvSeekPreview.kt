package com.lagradost.cloudstream4.desktop.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

/**
 * Pictures for the seek bar. A second, silent and always paused mpv opens the same video and jumps
 * to each hovered time's nearest full picture. Pictures are kept per [SeekPreview.BUCKET_MS], so
 * moving back and forth over the bar is instant after the first pass.
 */
internal class MpvSeekPreview(library: LibMpv) : SeekPreview {
    private val mpv = MpvCore(
        library,
        mapOf(
            "pause" to "yes",
            "aid" to "no",
            "sid" to "no",
            "keep-open" to "yes",
            "hr-seek" to "no",
            // One picture is wanted, not the minutes after it
            "demuxer-max-bytes" to "2MiB",
            "demuxer-max-back-bytes" to "0",
            "cache-secs" to "1",
            "cache-pause" to "no",
        ),
        block = false,
        name = "preview",
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val requests = Channel<Long>(Channel.CONFLATED)

    private val cache = object : LinkedHashMap<Long, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ImageBitmap>) = size > 400
    }

    /** The picture for the most recently requested time, or null while it loads. */
    override var thumbnail by mutableStateOf<ImageBitmap?>(null)
        private set

    @Volatile private var url: String? = null
    @Volatile private var wanted: Long? = null
    /** Done once the opening picture is there: the "landed" of opening must not pass for a jump's. */
    @Volatile private var loaded = CompletableDeferred<Unit>()
    @Volatile private var opened = false
    @Volatile private var landed: CompletableDeferred<Unit>? = null

    init {
        mpv.onEvent = { id, _, _ ->
            when (id) {
                LibMpv.EVENT_FILE_LOADED -> opened = true
                LibMpv.EVENT_PLAYBACK_RESTART -> if (opened && !loaded.complete(Unit)) landed?.complete(Unit)
            }
        }
        scope.launch { for (bucket in requests) grab(bucket) }
    }

    /** Opens [url] for previews, or closes the preview when null. Same url is a no-op. */
    override fun open(url: String?) {
        if (url == this.url) return
        this.url = url
        synchronized(cache) { cache.clear() }
        thumbnail = null
        wanted = null
        opened = false
        loaded = CompletableDeferred()
        if (url != null) mpv.command("loadfile", url, "replace") else mpv.command("stop")
    }

    /** Shows the picture near [timeMs], from the cache or by fetching it. */
    override fun request(timeMs: Long) {
        if (url == null) return
        val bucket = (timeMs / SeekPreview.BUCKET_MS).coerceAtLeast(0)
        wanted = bucket
        val cached = synchronized(cache) { cache[bucket] }
        if (cached != null) thumbnail = cached else requests.trySend(bucket)
    }

    private suspend fun grab(bucket: Long) {
        if (bucket != wanted || synchronized(cache) { bucket in cache }) return
        // A jump before the video has opened is refused
        if (withTimeoutOrNull(10_000) { loaded.await() } == null) return
        val from = url
        val signal = CompletableDeferred<Unit>()
        landed = signal
        // Middle of the bucket, so a picture stands for the seconds around it
        mpv.command("seek", ((bucket * SeekPreview.BUCKET_MS + SeekPreview.BUCKET_MS / 2) / 1000.0).toString(), "absolute+keyframes")
        if (withTimeoutOrNull(4_000) { signal.await() } == null) return
        val image = picture() ?: return
        if (from != url) return
        synchronized(cache) { cache[bucket] = image }
        if (wanted == bucket) thumbnail = image
    }

    private fun picture(): ImageBitmap? {
        val videoWidth = mpv.number("dwidth")?.toInt()?.takeIf { it > 0 } ?: return null
        val videoHeight = mpv.number("dheight")?.toInt()?.takeIf { it > 0 } ?: return null
        val width = SeekPreview.WIDTH
        val height = (width * videoHeight / videoWidth).coerceIn(2, width * 2)
        val bitmap = Bitmap().apply { allocPixels(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)) }
        val pixels = bitmap.peekPixels() ?: return null
        if (!mpv.draw(pixels.addr, width, height, bitmap.rowBytes)) return null
        bitmap.notifyPixelsChanged()
        return bitmap.asComposeImageBitmap()
    }

    override fun release() {
        scope.cancel()
        runCatching { mpv.close() }
    }
}
