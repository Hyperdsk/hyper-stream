package com.lagradost.cloudstream4.desktop.player

import com.sun.jna.Callback
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import java.util.concurrent.ConcurrentLinkedQueue

/** Media keys and headset buttons on a computer. Linux has no single way that needs nothing installed, so none there. */
object DesktopMediaControls {
    fun create(): MediaControls.Host? {
        val os = System.getProperty("os.name").lowercase()
        return when {
            os.contains("mac") -> MacMediaControls()
            os.contains("win") -> WindowsMediaKeys()
            else -> null
        }
    }
}

/**
 * The Mac's Now Playing: play and skip from the keyboard, AirPods, Control Center and the lock
 * screen. Through the Objective-C runtime, always on the main thread.
 */
internal class MacMediaControls : MediaControls.Host {
    private val objc = NativeLibrary.getInstance("objc")
    private val send = objc.getFunction("objc_msgSend", Function.C_CONVENTION, "UTF-8")
    private val mediaPlayer = NativeLibrary.getInstance("MediaPlayer")
    private val system = NativeLibrary.getInstance("System")

    private fun cls(name: String): Pointer = objc.getFunction("objc_getClass").invokePointer(arrayOf(name))
    private fun sel(name: String): Pointer = objc.getFunction("sel_registerName").invokePointer(arrayOf(name))
    private fun Pointer.send(selector: String, vararg args: Any?): Pointer? = send.invokePointer(arrayOf(this, sel(selector), *args))
    private fun string(text: String) = cls("NSString").send("stringWithUTF8String:", text)
    private fun number(value: Double) = cls("NSNumber").send("numberWithDouble:", value)
    /** One of MediaPlayer's named keys. */
    private fun key(name: String): Pointer = mediaPlayer.getGlobalVariableAddress(name).getPointer(0)

    private fun interface Work : Callback { fun invoke(context: Pointer?) }
    private fun interface Handler : Callback { fun invoke(self: Pointer?, selector: Pointer?, event: Pointer?): Long }
    private fun interface Picture : Callback { fun invoke(block: Pointer?, width: Double, height: Double): Pointer? }

    private val queue = ConcurrentLinkedQueue<() -> Unit>()
    // Kept as fields: native code calls these long after the call that hands them over
    private val drain = Work { queue.poll()?.let { work -> runCatching(work).onFailure { System.err.println("Now Playing: $it") } } }

    private fun onMain(work: () -> Unit) {
        queue += work
        system.getFunction("dispatch_async_f").invokeVoid(arrayOf(system.getGlobalVariableAddress("_dispatch_main_q"), null, drain))
    }

    @Volatile private var commands: MediaCommands? = null
    private var target: Pointer? = null
    private var artworkFor: String? = null
    private var artwork: Pointer? = null
    private var last: NowPlaying? = null

    private val names = listOf("play:", "pause:", "toggle:", "next:", "previous:", "forward:", "backward:", "position:")
    private val selectors by lazy { names.associateBy { Pointer.nativeValue(sel(it)) } }
    private val handler = Handler { _, selector, event ->
        val c = commands
        if (c == null) FAILED else {
            when (selectors[Pointer.nativeValue(selector)]) {
                "play:" -> c.play()
                "pause:" -> c.pause()
                "toggle:" -> c.toggle()
                "next:" -> c.next()
                "previous:" -> c.previous()
                "forward:" -> c.seekBy(last?.seekMs ?: 10_000)
                "backward:" -> c.seekBy(-(last?.seekMs ?: 10_000))
                "position:" -> if (event != null) c.seekTo((send.invokeDouble(arrayOf(event, sel("positionTime"))) * 1000).toLong())
            }
            SUCCESS
        }
    }

    private fun command(name: String): Pointer? = cls("MPRemoteCommandCenter").send("sharedCommandCenter")?.send(name)

    /** Takes the commands, once: a small class of our own whose methods all lead to [handler]. */
    private fun register() {
        if (target != null) return
        val type = objc.getFunction("objc_allocateClassPair").invokePointer(arrayOf(cls("NSObject"), "HyperStreamMediaTarget", 0L))
            ?: cls("HyperStreamMediaTarget")
        names.forEach { objc.getFunction("class_addMethod").invokeInt(arrayOf(type, sel(it), handler, "q@:@")) }
        runCatching { objc.getFunction("objc_registerClassPair").invokeVoid(arrayOf(type)) }
        val made = type.send("new") ?: return
        target = made
        listOf(
            "playCommand" to "play:", "pauseCommand" to "pause:", "togglePlayPauseCommand" to "toggle:",
            "nextTrackCommand" to "next:", "previousTrackCommand" to "previous:",
            "skipForwardCommand" to "forward:", "skipBackwardCommand" to "backward:", "changePlaybackPositionCommand" to "position:",
        ).forEach { (command, action) -> command(command)?.send("addTarget:action:", made, sel(action)) }
    }

    override fun show(now: NowPlaying, commands: MediaCommands) {
        this.commands = commands
        onMain {
            register()
            last = now
            command("nextTrackCommand")?.send("setEnabled:", if (now.hasNext) 1 else 0)
            command("previousTrackCommand")?.send("setEnabled:", if (now.hasPrevious) 1 else 0)
            val step = cls("NSArray").send("arrayWithObject:", number(now.seekMs / 1000.0))
            listOf("skipForwardCommand", "skipBackwardCommand").forEach { command(it)?.send("setPreferredIntervals:", step) }
            publish(now)
        }
        loadArtwork(now)
    }

    private fun center() = cls("MPNowPlayingInfoCenter").send("defaultCenter")

    private fun publish(now: NowPlaying) {
        val info = cls("NSMutableDictionary").send("dictionary") ?: return
        fun put(key: String, value: Pointer?) { if (value != null) info.send("setObject:forKey:", value, key(key)) }
        put("MPMediaItemPropertyTitle", string(now.title))
        now.subtitle?.let { put("MPMediaItemPropertyArtist", string(it)) }
        if (now.lengthMs > 0) put("MPMediaItemPropertyPlaybackDuration", number(now.lengthMs / 1000.0))
        put("MPNowPlayingInfoPropertyElapsedPlaybackTime", number(now.positionMs / 1000.0))
        put("MPNowPlayingInfoPropertyPlaybackRate", number(if (now.playing) now.rate.toDouble() else 0.0))
        if (artworkFor == now.posterUrl) put("MPMediaItemPropertyArtwork", artwork)
        center()?.send("setNowPlayingInfo:", info)
        center()?.send("setPlaybackState:", if (now.playing) PLAYING else PAUSED)
    }

    override fun hide() {
        commands = null
        onMain {
            if (last == null) return@onMain
            last = null
            center()?.send("setNowPlayingInfo:", null)
            center()?.send("setPlaybackState:", STOPPED)
        }
    }

    // ---------- The poster ----------

    private var image: Pointer? = null
    private val picture = Picture { _, _, _ -> image }
    private var block: Memory? = null
    @Volatile private var loading: String? = null

    /** MPMediaItemArtwork asks for its picture through a block, which is a small struct: kind, flags, function, description. */
    private fun pictureBlock(): Memory = block ?: run {
        val description = Memory(16).apply { setLong(0, 0); setLong(8, 32) }
        described = description
        Memory(32).apply {
            setPointer(0, system.getGlobalVariableAddress("_NSConcreteGlobalBlock"))
            setInt(8, 1 shl 28)
            setInt(12, 0)
            setPointer(16, com.sun.jna.CallbackReference.getFunctionPointer(picture))
            setPointer(24, description)
        }.also { block = it }
    }
    private var described: Memory? = null

    private fun loadArtwork(now: NowPlaying) {
        val url = now.posterUrl ?: return
        if (url == artworkFor || url == loading) return
        loading = url
        Thread {
            val bytes = MediaControls.poster(now) ?: return@Thread
            onMain {
                if (loading != url) return@onMain
                val memory = Memory(bytes.size.toLong()).apply { write(0, bytes, 0, bytes.size) }
                val data = cls("NSData").send("dataWithBytes:length:", memory, bytes.size.toLong())
                val made = cls("NSImage").send("alloc")?.send("initWithData:", data) ?: return@onMain
                image?.send("release")
                artwork?.send("release")
                image = made
                artwork = cls("MPMediaItemArtwork").send("alloc")?.send("initWithBoundsSize:requestHandler:", 600.0, 900.0, pictureBlock())
                artworkFor = url
                last?.let(::publish)
            }
        }.apply { isDaemon = true; name = "now-playing-poster" }.start()
    }

    /** What the system was told, for tests: the title it shows. */
    internal fun titleShown(): String? {
        val info = center()?.send("nowPlayingInfo") ?: return null
        val title = info.send("objectForKey:", key("MPMediaItemPropertyTitle")) ?: return null
        return title.send("UTF8String")?.getString(0, "UTF-8")
    }

    /** Presses a command as the system would, for tests. */
    internal fun press(selector: String) { target?.send(selector, null) }

    private companion object {
        const val SUCCESS = 0L
        const val FAILED = 200L
        const val PLAYING = 1L
        const val PAUSED = 2L
        const val STOPPED = 3L
    }
}

/**
 * Windows: the keyboard's media keys, taken while the player is open. Windows sends them to
 * whoever asked for them, whichever window is in front.
 */
internal class WindowsMediaKeys : MediaControls.Host {
    @Volatile private var commands: MediaCommands? = null
    private var thread: Thread? = null
    @Volatile private var threadId = 0

    @Synchronized
    override fun show(now: NowPlaying, commands: MediaCommands) {
        this.commands = commands
        if (thread != null) return
        thread = Thread {
            runCatching {
                val user32 = NativeLibrary.getInstance("user32")
                threadId = NativeLibrary.getInstance("kernel32").getFunction("GetCurrentThreadId").invokeInt(emptyArray())
                val keys = listOf(NEXT, PREVIOUS, STOP, PLAY_PAUSE)
                keys.forEach { user32.getFunction("RegisterHotKey").invokeInt(arrayOf(null, it, NO_REPEAT, it)) }
                val message = Memory(64)
                val get = user32.getFunction("GetMessageW")
                while (get.invokeInt(arrayOf(message, null, 0, 0)) > 0) {
                    if (message.getInt(Native.POINTER_SIZE.toLong()) != WM_HOTKEY) continue
                    val c = this.commands ?: continue
                    when (message.getPointer(2L * Native.POINTER_SIZE).let(Pointer::nativeValue).toInt()) {
                        NEXT -> c.next()
                        PREVIOUS -> c.previous()
                        STOP -> c.pause()
                        PLAY_PAUSE -> c.toggle()
                    }
                }
                keys.forEach { user32.getFunction("UnregisterHotKey").invokeInt(arrayOf(null, it)) }
            }.onFailure { System.err.println("Media keys: $it") }
        }.apply { isDaemon = true; name = "media-keys"; start() }
    }

    @Synchronized
    override fun hide() {
        commands = null
        if (thread == null) return
        thread = null
        runCatching { NativeLibrary.getInstance("user32").getFunction("PostThreadMessageW").invokeInt(arrayOf(threadId, WM_QUIT, null, null)) }
    }

    private companion object {
        const val NEXT = 0xB0
        const val PREVIOUS = 0xB1
        const val STOP = 0xB2
        const val PLAY_PAUSE = 0xB3
        const val NO_REPEAT = 0x4000
        const val WM_HOTKEY = 0x0312
        const val WM_QUIT = 0x0012
    }
}
