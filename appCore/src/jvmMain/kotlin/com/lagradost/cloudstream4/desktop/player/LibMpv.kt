package com.lagradost.cloudstream4.desktop.player

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.DoubleByReference
import com.sun.jna.ptr.PointerByReference
import java.io.File

/** The part of libmpv's C interface the app uses (mpv/client.h and mpv/render.h). */
internal interface LibMpv : Library {
    fun mpv_create(): Pointer?
    fun mpv_set_option_string(handle: Pointer, name: String, value: String): Int
    fun mpv_initialize(handle: Pointer): Int
    fun mpv_terminate_destroy(handle: Pointer)
    fun mpv_error_string(error: Int): String
    fun mpv_command_async(handle: Pointer, reply: Long, args: Array<String?>): Int
    fun mpv_set_property_async(handle: Pointer, reply: Long, name: String, format: Int, data: Pointer): Int
    fun mpv_get_property(handle: Pointer, name: String, format: Int, data: DoubleByReference): Int
    fun mpv_get_property_string(handle: Pointer, name: String): Pointer?
    fun mpv_free(data: Pointer)
    fun mpv_observe_property(handle: Pointer, reply: Long, name: String, format: Int): Int
    fun mpv_request_log_messages(handle: Pointer, level: String): Int
    fun mpv_wait_event(handle: Pointer, timeout: Double): Pointer
    fun mpv_wakeup(handle: Pointer)

    fun mpv_render_context_create(result: PointerByReference, handle: Pointer, params: Pointer): Int
    fun mpv_render_context_set_update_callback(context: Pointer, callback: RenderUpdate?, data: Pointer?)
    fun mpv_render_context_update(context: Pointer): Long
    fun mpv_render_context_render(context: Pointer, params: Pointer): Int
    fun mpv_render_context_free(context: Pointer)

    fun interface RenderUpdate : Callback {
        fun invoke(data: Pointer?)
    }

    companion object {
        const val FORMAT_NONE = 0
        const val FORMAT_STRING = 1
        const val FORMAT_FLAG = 3
        const val FORMAT_DOUBLE = 5

        const val EVENT_SHUTDOWN = 1
        const val EVENT_LOG_MESSAGE = 2
        const val EVENT_COMMAND_REPLY = 5
        const val EVENT_START_FILE = 6
        const val EVENT_END_FILE = 7
        const val EVENT_FILE_LOADED = 8
        const val EVENT_PLAYBACK_RESTART = 21
        const val EVENT_PROPERTY_CHANGE = 22

        const val END_FILE_ERROR = 4

        /** The library's file name on this system. */
        private val fileName = System.getProperty("os.name").lowercase().let {
            when {
                it.startsWith("mac") -> "libmpv.2.dylib"
                it.startsWith("win") -> "libmpv-2.dll"
                else -> "libmpv.so.2"
            }
        }

        /** Why the player couldn't start, for the log. */
        val instance: LibMpv? by lazy {
            runCatching {
                // In the installed app, and with ./gradlew run; tests say where it is
                val folder = System.getProperty("hyperstream.player.dir") ?: System.getProperty("compose.application.resources.dir")
                val file = File(checkNotNull(folder) { "no folder for the player's library" }, fileName)
                check(file.isFile) { "$file is missing" }
                plainNumbers()
                // mpv takes UTF-8; Java on Windows would send the system's own encoding
                Native.load(file.absolutePath, LibMpv::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
            }.onFailure { PlayerLog.log("the player's library didn't load: $it") }.getOrNull()
        }

        private interface CLibrary : Library {
            fun setlocale(category: Int, locale: String): String?
        }

        /** mpv refuses to start unless numbers are written with a dot. Java sets the system's own way. */
        private fun plainNumbers() {
            val os = System.getProperty("os.name").lowercase()
            val numeric = if (os.startsWith("mac") || os.startsWith("win")) 4 else 1
            val libraries = if (os.startsWith("win")) listOf("ucrtbase", "msvcrt") else listOf("c")
            libraries.forEach { name ->
                // The first use of JNA: if it can't start, only this failure says why
                runCatching { Native.load(name, CLibrary::class.java).setlocale(numeric, "C") }
                    .onFailure { PlayerLog.log("couldn't set how numbers are written in $name: $it") }
            }
        }
    }
}

/**
 * One mpv with its event thread, drawing into the app's own memory. Both the player and the seek
 * bar's previews are one of these. Commands and settings are sent without waiting: a stream that
 * hangs never holds up the app's window.
 *
 * @param block wait with each picture until its time has come; previews want theirs at once
 */
internal class MpvCore(private val mpv: LibMpv, options: Map<String, String>, private val block: Boolean, name: String) {
    /** Called on mpv's own thread for every event, with its id and data. */
    @Volatile var onEvent: (id: Int, reply: Long, data: Pointer?) -> Unit = { _, _, _ -> }

    /** Called on the drawing thread when there is a new picture. */
    @Volatile var onPicture: () -> Unit = {}

    private val handle: Pointer
    private val context: Pointer
    @Volatile private var closed = false
    private val wake = Object()
    private var pictureDue = false

    // Kept here: JNA lets a callback be collected once nothing in Java holds it
    private val update = LibMpv.RenderUpdate {
        synchronized(wake) { pictureDue = true; wake.notifyAll() }
    }
    private val events: Thread
    private val drawing: Thread

    init {
        val created = checkNotNull(mpv.mpv_create()) { "mpv_create failed" }
        try {
            (BASE_OPTIONS + options).forEach { (key, value) ->
                val result = mpv.mpv_set_option_string(created, key, value)
                if (result < 0) PlayerLog.log("option $key=$value: ${mpv.mpv_error_string(result)}")
            }
            mpv.mpv_request_log_messages(created, System.getenv("HYPER_PLAYER_LOG") ?: "warn")
            check(mpv.mpv_initialize(created)) { "mpv_initialize" }
            val result = PointerByReference()
            check(mpv.mpv_render_context_create(result, created, parameters(PARAM_API_TYPE to text("sw")))) { "render context" }
            context = result.value
        } catch (e: Throwable) {
            mpv.mpv_terminate_destroy(created)
            throw e
        }
        handle = created
        mpv.mpv_render_context_set_update_callback(context, update, null)
        events = Thread(::readEvents, "$name-events").apply { isDaemon = true; start() }
        drawing = Thread(::waitForPictures, "$name-pictures").apply { isDaemon = true; start() }
    }

    private inline fun check(result: Int, what: () -> String) {
        if (result < 0) error("${what()}: ${mpv.mpv_error_string(result)}")
    }

    fun command(vararg args: String, reply: Long = 0) {
        if (!closed) mpv.mpv_command_async(handle, reply, arrayOf(*args, null))
    }

    fun set(name: String, value: String) {
        if (closed) return
        // A char** to the value; mpv copies it before this returns
        val string = Memory((value.toByteArray().size + 1).toLong()).apply { setString(0, value, "UTF-8") }
        val data = Memory(Native.POINTER_SIZE.toLong()).apply { setPointer(0, string) }
        mpv.mpv_set_property_async(handle, 0, name, LibMpv.FORMAT_STRING, data)
    }

    fun set(name: String, value: Boolean) = set(name, if (value) "yes" else "no")
    fun set(name: String, value: Double) = set(name, value.toBigDecimal().toPlainString())

    fun observe(name: String, format: Int, reply: Long = 0) {
        mpv.mpv_observe_property(handle, reply, name, format)
    }

    fun string(name: String): String? {
        if (closed) return null
        val value = mpv.mpv_get_property_string(handle, name) ?: return null
        return value.getString(0, "UTF-8").also { mpv.mpv_free(value) }
    }

    fun number(name: String): Double? {
        if (closed) return null
        val value = DoubleByReference()
        return if (mpv.mpv_get_property(handle, name, LibMpv.FORMAT_DOUBLE, value) >= 0) value.value else null
    }

    fun error(code: Int): String = mpv.mpv_error_string(code)

    private fun readEvents() {
        while (!closed) {
            val event = mpv.mpv_wait_event(handle, 1.0)
            val id = event.getInt(0)
            if (id == LibMpv.EVENT_SHUTDOWN) return
            val data = event.getPointer(16)
            if (id == LibMpv.EVENT_LOG_MESSAGE) {
                PlayerLog.log("${data.getPointer(8).getString(0)} ${data.getPointer(0).getString(0)}: ${withoutLinks(data.getPointer(16).getString(0, "UTF-8").trim())}")
            } else if (id != 0) {
                runCatching { onEvent(id, event.getLong(8), data) }.onFailure { PlayerLog.log("event $id: $it") }
            }
        }
    }

    private fun waitForPictures() {
        while (!closed) {
            synchronized(wake) {
                while (!pictureDue && !closed) wake.wait()
                pictureDue = false
            }
            if (closed) return
            val due = synchronized(this) { if (closed) 0L else mpv.mpv_render_context_update(context) }
            if (due and FRAME != 0L) {
                runCatching { onPicture() }.onFailure { PlayerLog.log("picture: $it") }
            }
        }
    }

    private var target: Memory? = null
    private val size = Memory(8)
    private val stride = Memory(8)
    private val format = text("bgr0")
    private val wait = Memory(4).apply { setInt(0, if (block) 1 else 0) }

    /** Draws the current picture, subtitles included, into the memory at [address]. */
    @Synchronized
    fun draw(address: Long, width: Int, height: Int, rowBytes: Int): Boolean {
        if (closed) return false
        size.setInt(0, width)
        size.setInt(4, height)
        stride.setLong(0, rowBytes.toLong())
        val parameters = parameters(
            PARAM_SW_SIZE to size, PARAM_SW_FORMAT to format, PARAM_SW_STRIDE to stride, PARAM_SW_POINTER to Pointer(address),
            PARAM_BLOCK_FOR_TARGET_TIME to wait,
        )
        target = parameters
        return mpv.mpv_render_context_render(context, parameters) >= 0
    }

    /** Ends playback and frees everything. Waits for a picture being drawn. */
    fun close() {
        if (closed) return
        closed = true
        synchronized(wake) { wake.notifyAll() }
        mpv.mpv_wakeup(handle)
        if (Thread.currentThread() !== drawing) drawing.join()
        if (Thread.currentThread() !== events) events.join()
        synchronized(this) {
            mpv.mpv_render_context_set_update_callback(context, null, null)
            mpv.mpv_render_context_free(context)
        }
        mpv.mpv_terminate_destroy(handle)
    }

    companion object {
        private const val PARAM_API_TYPE = 1
        private const val PARAM_BLOCK_FOR_TARGET_TIME = 12
        private const val PARAM_SW_SIZE = 17
        private const val PARAM_SW_FORMAT = 18
        private const val PARAM_SW_STRIDE = 19
        private const val PARAM_SW_POINTER = 20
        private const val FRAME = 1L

        /** What every mpv here is started with. */
        private val BASE_OPTIONS = mapOf(
            // Only what's set here: not the user's own mpv settings, scripts or yt-dlp
            "config" to "no",
            "vo" to "libmpv",
            "idle" to "yes",
            "osd-level" to "0",
            "input-default-bindings" to "no",
            // The processor draws the picture, so take the fast ways of converting and scaling it
            "profile" to "sw-fast",
            // Decoded by the graphics chip where it can, then copied back for drawing
            "hwdec" to (System.getenv("HYPER_PLAYER_HWDEC") ?: "auto-copy"),
            // The app gives it the exact shape of the picture
            "keepaspect" to "no",
            // A busy host (429, 503) is asked again after 1, 3 and 7 seconds, not given up at once
            "stream-lavf-o" to "reconnect_on_http_error=%7%429,503,reconnect_delay_max=8",
            // Live streams start four segments from the end, not three: less often out of video.
            // Segments named anything (.html, .jpg, none) are common; FFmpeg refuses them by itself
            "demuxer-lavf-o" to "live_start_index=-4,extension_picky=0,allowed_extensions=ALL,allowed_segment_extensions=ALL",
        )

        private fun text(value: String) = Memory((value.length + 1).toLong()).apply { setString(0, value) }

        /** An mpv_render_param array: a type and a pointer each, ended by a zero type. */
        private fun parameters(vararg values: Pair<Int, Pointer>): Memory = Memory(16L * (values.size + 1)).apply {
            clear()
            values.forEachIndexed { i, (type, value) ->
                setInt(16L * i, type)
                setPointer(16L * i + 8, value)
            }
        }

        private val link = Regex("https?://[^\\s'\"]+")

        /** Links in the log are shortened to their host: they hold tokens. */
        internal fun withoutLinks(message: String): String = link.replace(message) { StreamLog.host(it.value) }
    }
}
