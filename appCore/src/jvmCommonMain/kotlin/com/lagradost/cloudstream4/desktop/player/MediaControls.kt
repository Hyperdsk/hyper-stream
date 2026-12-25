package com.lagradost.cloudstream4.desktop.player

import com.lagradost.cloudstream3.app
import okhttp3.Request

/** What is playing, for the system's own controls. */
data class NowPlaying(
    val title: String,
    val subtitle: String?,
    val posterUrl: String?,
    val posterHeaders: Map<String, String>?,
    val lengthMs: Long,
    val positionMs: Long,
    val playing: Boolean,
    val rate: Float,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
    val seekMs: Long,
)

/** What a headset button, media key or lock screen can ask of the player. Safe to call from any thread. */
interface MediaCommands {
    fun play()
    fun pause()
    fun toggle()
    fun next()
    fun previous()
    fun seekTo(ms: Long)
    fun seekBy(ms: Long)
}

/**
 * The system's controls for what's playing: headset buttons and media keys, the phone's lock screen
 * and notification, the Mac's Control Center. The app sets [host] when it starts; without one
 * (tests, Linux) nothing happens.
 */
object MediaControls {
    interface Host {
        /** Called when something changed, not for every tick of the clock. */
        fun show(now: NowPlaying, commands: MediaCommands)
        fun hide()
    }

    @Volatile var host: Host? = null

    /** The poster's file, for the picture shown with the controls. Not on the main thread. */
    fun poster(now: NowPlaying): ByteArray? = runCatching {
        val request = Request.Builder().url(now.posterUrl!!).apply { now.posterHeaders?.forEach { (k, v) -> header(k, v) } }.build()
        app.baseClient.newCall(request).execute().use { r -> if (r.isSuccessful) r.body.bytes().takeIf { it.isNotEmpty() } else null }
    }.getOrNull()
}
