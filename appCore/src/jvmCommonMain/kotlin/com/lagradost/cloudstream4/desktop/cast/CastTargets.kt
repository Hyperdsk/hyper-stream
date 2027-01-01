package com.lagradost.cloudstream4.desktop.cast

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** How the TV is doing. */
data class TargetState(
    val playing: Boolean = false,
    val buffering: Boolean = true,
    val started: Boolean = false,
    val timeMs: Long = 0,
    val lengthMs: Long = 0,
    val ended: Boolean = false,
    val error: String? = null,
    /** 0 to 100, or null while it isn't known. */
    val volume: Int? = null,
    val muted: Boolean = false,
    /** Why it's gone: turned off, or someone else took it. */
    val gone: String? = null,
)

/** What to play. [subtitles] is where a .vtt file of them is. */
data class CastVideo(val url: String, val type: String, val title: String, val startMs: Long, val subtitles: String?)

/** A TV that is connected to. Its commands don't wait for the TV. */
internal abstract class CastTarget(first: TargetState = TargetState()) {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    protected val _state = MutableStateFlow(first)
    val state: StateFlow<TargetState> = _state.asStateFlow()
    private val order = Mutex()

    /** Commands go one after another; one that fails doesn't end the others. */
    protected fun tell(work: suspend () -> Unit) { scope.launch { order.withLock { runCatching { work() }.onFailure { System.err.println("Cast: $it") } } } }

    /** True once it's ready for [load]. */
    abstract suspend fun connect(): Boolean
    abstract fun load(video: CastVideo)
    abstract fun play()
    abstract fun pause()
    abstract fun seek(ms: Long)
    abstract fun volume(percent: Int)
    abstract fun mute(on: Boolean)
    abstract fun stop()
    /** Leaves the TV, with nothing playing. */
    open fun close() { scope.launch { delay(1_500); scope.cancel() } }
}

/** Google Cast: messages over TLS, to the player every Chromecast and Google TV comes with. */
internal class ChromecastTarget(private val device: CastDevice.Chromecast) : CastTarget() {
    private var socket: SSLSocket? = null
    private var out: DataOutputStream? = null
    private val app = CompletableDeferred<String>()
    @Volatile private var session: String? = null
    /** The video's number, and the one before it, of which news can still come. */
    @Volatile private var media: Int? = null
    @Volatile private var before: Int? = null
    @Volatile private var heardAt = System.nanoTime()
    private var request = 0

    override suspend fun connect(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            // They sign their own certificates, and the user chose this one on their own network
            val trust = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = Unit
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
            val s = tls.socketFactory.createSocket() as SSLSocket
            socket = s
            s.connect(InetSocketAddress(device.address, device.port), 5_000)
            // One that answers and then says nothing isn't waited for
            s.soTimeout = 10_000
            s.startHandshake()
            s.soTimeout = 0
            out = DataOutputStream(s.outputStream)
            scope.launch { listen(DataInputStream(s.inputStream)) }
            send(DEVICE, CONNECTION, mapOf("type" to "CONNECT"))
            send(DEVICE, RECEIVER, mapOf("type" to "LAUNCH", "appId" to PLAYER))
            val ready = withTimeoutOrNull(20_000) { app.await() } != null
            if (ready) scope.launch { keepUp() }
            ready
        }.getOrDefault(false).also { if (!it) close() }
    }

    private suspend fun keepUp() {
        var beat = 0
        while (true) {
            delay(1_000)
            if (System.nanoTime() - heardAt > 20_000_000_000) return gone("${device.name} doesn't answer any more.")
            if (beat++ % 5 == 0) runCatching { send(DEVICE, HEARTBEAT, mapOf("type" to "PING"), numbered = false) }
            media?.let { m -> runCatching { send(app.await(), MEDIA, mapOf("type" to "GET_STATUS", "mediaSessionId" to m)) } }
        }
    }

    private fun gone(why: String) = _state.update { if (it.gone != null) it else it.copy(gone = why, playing = false) }

    /** One message: its length, then a protocol buffer of six fields. */
    @Synchronized
    private fun send(to: String, namespace: String, message: Map<String, Any?>, numbered: Boolean = true) {
        val text = jsonMapper.writeValueAsString(if (numbered) message + ("requestId" to ++request) else message)
        val bytes = encode(SENDER, to, namespace, text)
        val o = out ?: return
        o.writeInt(bytes.size)
        o.write(bytes)
        o.flush()
    }

    private fun listen(input: DataInputStream) {
        runCatching {
            while (true) {
                val length = input.readInt()
                check(length in 1..1_000_000)
                val (from, namespace, text) = decode(ByteArray(length).also(input::readFully)) ?: continue
                heardAt = System.nanoTime()
                val message = runCatching { jsonMapper.readTree(text) }.getOrNull() ?: continue
                when (message.path("type").asText()) {
                    "PING" -> send(from, HEARTBEAT, mapOf("type" to "PONG"), numbered = false)
                    "RECEIVER_STATUS" -> receiver(message.path("status"))
                    "MEDIA_STATUS" -> message.path("status").forEach(::playing)
                    "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST" -> if (namespace == MEDIA && media == null) failed()
                    "LAUNCH_ERROR" -> gone("${device.name} couldn't start its player.")
                    "CLOSE" -> if (app.isCompleted && from != DEVICE) gone("${device.name} was taken over or stopped.")
                }
            }
        }
        gone("${device.name} disconnected.")
    }

    private fun failed() = _state.update { it.copy(error = "${device.name} can't play this source.", playing = false, buffering = false) }

    private fun receiver(status: JsonNode) {
        status.path("volume").let { v -> _state.update { it.copy(volume = v.path("level").takeIf { l -> l.isNumber }?.let { l -> (l.asDouble() * 100).toInt() } ?: it.volume, muted = v.path("muted").asBoolean(it.muted)) } }
        if (!status.has("applications") && !app.isCompleted) return
        val ours = status.path("applications").firstOrNull { it.path("appId").asText() == PLAYER }
        if (ours == null) {
            // Until it has started, another one can still be there
            if (app.isCompleted) gone("${device.name} was taken over or stopped.")
            return
        }
        if (app.isCompleted) return
        val transport = ours.path("transportId").asText()
        session = ours.path("sessionId").asText()
        send(transport, CONNECTION, mapOf("type" to "CONNECT"))
        app.complete(transport)
    }

    private fun playing(s: JsonNode) {
        val id = s.path("mediaSessionId").asInt()
        if (id == before) return
        media = id
        val state = s.path("playerState").asText()
        val idle = if (state == "IDLE") s.path("idleReason").asText() else null
        if (idle == "ERROR") return failed()
        _state.update {
            it.copy(
                playing = state == "PLAYING" || state == "BUFFERING" && it.playing, buffering = state == "BUFFERING" || state == "LOADING",
                started = it.started || state == "PLAYING" || state == "PAUSED",
                // Idle, it's at 0 again
                timeMs = if (idle != null) it.timeMs else s.path("currentTime").takeIf { t -> t.isNumber }?.let { t -> (t.asDouble() * 1000).toLong() } ?: it.timeMs,
                lengthMs = s.path("media").path("duration").takeIf { d -> d.isNumber }?.let { d -> (d.asDouble() * 1000).toLong() } ?: it.lengthMs,
                ended = idle == "FINISHED",
            )
        }
        if (idle == "CANCELLED") gone("${device.name} was stopped.")
    }

    override fun load(video: CastVideo) {
        before = media ?: before
        media = null
        _state.update { TargetState(timeMs = video.startMs, volume = it.volume, muted = it.muted, gone = it.gone) }
        val content = buildMap {
            put("contentId", video.url); put("contentType", video.type); put("streamType", "BUFFERED")
            put("metadata", mapOf("metadataType" to 0, "title" to video.title))
            if (video.subtitles != null) put("tracks", listOf(mapOf("trackId" to 1, "type" to "TEXT", "subtype" to "SUBTITLES", "trackContentId" to video.subtitles, "trackContentType" to CastRelay.VTT, "name" to "Subtitles", "language" to "en")))
        }
        tell {
            send(app.await(), MEDIA, mapOf("type" to "LOAD", "sessionId" to session, "media" to content, "autoplay" to true, "currentTime" to video.startMs / 1000.0, "activeTrackIds" to if (video.subtitles != null) listOf(1) else emptyList()))
        }
    }

    private fun command(type: String, more: Map<String, Any?> = emptyMap()) = tell { media?.let { send(app.await(), MEDIA, mapOf("type" to type, "mediaSessionId" to it) + more) } }
    override fun play() = command("PLAY")
    override fun pause() = command("PAUSE")
    override fun seek(ms: Long) = command("SEEK", mapOf("currentTime" to ms / 1000.0))
    override fun stop() { before = media ?: before; command("STOP") }
    override fun volume(percent: Int) = tell { send(DEVICE, RECEIVER, mapOf("type" to "SET_VOLUME", "volume" to mapOf("level" to percent.coerceIn(0, 100) / 100.0))) }
    override fun mute(on: Boolean) = tell { send(DEVICE, RECEIVER, mapOf("type" to "SET_VOLUME", "volume" to mapOf("muted" to on))) }

    override fun close() {
        tell {
            session?.let { send(DEVICE, RECEIVER, mapOf("type" to "STOP", "sessionId" to it)) }
            runCatching { socket?.close() }
        }
        super.close()
    }

    companion object {
        /** Google's own player, on every device. */
        private const val PLAYER = "CC1AD845"
        private const val SENDER = "sender-0"
        private const val DEVICE = "receiver-0"
        private const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        private const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        private const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
        private const val MEDIA = "urn:x-cast:com.google.cast.media"

        internal fun encode(from: String, to: String, namespace: String, text: String): ByteArray = ByteArrayOutputStream().apply {
            fun number(n: Int) { var v = n; while (v > 0x7f) { write(v and 0x7f or 0x80); v = v ushr 7 }; write(v) }
            fun string(field: Int, s: String) { val b = s.toByteArray(); number(field shl 3 or 2); number(b.size); write(b) }
            number(1 shl 3); number(0)
            string(2, from); string(3, to); string(4, namespace)
            number(5 shl 3); number(0)
            string(6, text)
        }.toByteArray()

        /** Who it's from, its namespace and text; null for one of bytes. */
        internal fun decode(message: ByteArray): Triple<String, String, String>? {
            var i = 0
            fun number(): Int { var v = 0; var shift = 0; while (true) { val b = message[i++].toInt(); v = v or (b and 0x7f shl shift); if (b and 0x80 == 0) return v; shift += 7 } }
            val strings = HashMap<Int, String>()
            while (i < message.size) {
                val tag = number()
                when (tag and 7) {
                    0 -> number()
                    2 -> { val length = number(); strings[tag ushr 3] = String(message, i, length); i += length }
                    else -> return null
                }
            }
            return Triple(strings[2] ?: return null, strings[4] ?: return null, strings[6] ?: return null)
        }
    }
}

/** DLNA: the TV is asked how it's doing every second, as few tell by themselves. */
internal class DlnaTarget(private val device: CastDevice.Dlna) : CastTarget() {
    private val client = app.baseClient.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
    /** Where to go once it plays: a TV can't be told before. */
    @Volatile private var startAt = 0L
    @Volatile private var loaded = false
    /** Stopped is what it says before it starts, too. */
    @Volatile private var ran = false

    private fun ask(address: String, service: String, action: String, arguments: String = ""): String {
        val type = "urn:schemas-upnp-org:service:$service:1"
        val body = """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="$type"><InstanceID>0</InstanceID>$arguments</u:$action></s:Body></s:Envelope>"""
        val request = Request.Builder().url(address).header("SOAPACTION", "\"$type#$action\"").post(body.toByteArray().toRequestBody("text/xml; charset=\"utf-8\"".toMediaType())).build()
        return client.newCall(request).execute().use { if (it.isSuccessful) it.body.string() else throw java.io.IOException("$action: ${it.code} ${CastDevices.tag(it.body.string(), "errorDescription").orEmpty()}") }
    }

    private fun transport(action: String, arguments: String = "") = ask(device.transport, "AVTransport", action, arguments)
    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    override suspend fun connect(): Boolean = withContext(Dispatchers.IO) {
        val answers = runCatching { transport("GetTransportInfo") }.isSuccess
        if (answers) {
            device.rendering?.let { r -> runCatching { ask(r, "RenderingControl", "GetVolume", "<Channel>Master</Channel>") }.getOrNull()?.let { CastDevices.tag(it, "CurrentVolume")?.toIntOrNull() } }?.let { v -> _state.update { it.copy(volume = v) } }
            scope.launch { keepUp() }
        } else close()
        answers
    }

    private suspend fun keepUp() {
        var silent = 0
        while (true) {
            delay(1_000)
            if (!loaded) continue
            val now = runCatching { CastDevices.tag(transport("GetTransportInfo"), "CurrentTransportState") to transport("GetPositionInfo") }.getOrNull()
            if (now == null) {
                if (++silent >= 10) return _state.update { it.copy(gone = "${device.name} doesn't answer any more.", playing = false) }
                continue
            }
            silent = 0
            if (!loaded) continue
            seen(now.first.orEmpty(), millis(CastDevices.tag(now.second, "RelTime")), millis(CastDevices.tag(now.second, "TrackDuration")))
        }
    }

    private fun seen(state: String, time: Long?, length: Long?) {
        val running = state == "PLAYING" || state == "PAUSED_PLAYBACK"
        if (running) {
            ran = true
            if (startAt > 0) {
                val to = startAt
                startAt = 0
                return seek(to)
            }
        }
        val stopped = ran && (state == "STOPPED" || state == "NO_MEDIA_PRESENT")
        _state.update {
            val nearEnd = it.lengthMs > 0 && it.timeMs >= it.lengthMs - 30_000
            it.copy(
                playing = state == "PLAYING" || state == "TRANSITIONING" && it.playing, buffering = state == "TRANSITIONING", started = it.started || running,
                timeMs = if (running && time != null) time else it.timeMs, lengthMs = length?.takeIf { l -> l > 0 } ?: it.lengthMs,
                ended = stopped && nearEnd, gone = if (stopped && !nearEnd) "${device.name} was stopped." else it.gone,
            )
        }
    }

    override fun load(video: CastVideo) {
        loaded = false
        _state.update { TargetState(timeMs = video.startMs, volume = it.volume, muted = it.muted, gone = it.gone) }
        val about = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="0" parentID="-1" restricted="1"><dc:title>${escape(video.title)}</dc:title><upnp:class>object.item.videoItem.movie</upnp:class><res protocolInfo="http-get:*:${video.type}:DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01700000000000000000000000000000">${escape(video.url)}</res></item></DIDL-Lite>"""
        tell {
            runCatching { transport("Stop") }
            runCatching {
                transport("SetAVTransportURI", "<CurrentURI>${escape(video.url)}</CurrentURI><CurrentURIMetaData>${escape(about)}</CurrentURIMetaData>")
                transport("Play", "<Speed>1</Speed>")
            }.onSuccess {
                ran = false
                startAt = video.startMs
                loaded = true
            }.onFailure { _state.update { it.copy(error = "${device.name} can't play this source.", buffering = false) } }
        }
    }

    override fun play() = tell { transport("Play", "<Speed>1</Speed>") }
    override fun pause() = tell { transport("Pause") }
    override fun seek(ms: Long) {
        _state.update { it.copy(timeMs = ms) }
        tell { transport("Seek", "<Unit>REL_TIME</Unit><Target>${clock(ms)}</Target>") }
    }
    override fun stop() { loaded = false; tell { transport("Stop") } }
    override fun volume(percent: Int) = tell {
        device.rendering?.let { ask(it, "RenderingControl", "SetVolume", "<Channel>Master</Channel><DesiredVolume>${percent.coerceIn(0, 100)}</DesiredVolume>") }
        _state.update { it.copy(volume = percent.coerceIn(0, 100)) }
    }
    override fun mute(on: Boolean) = tell {
        device.rendering?.let { ask(it, "RenderingControl", "SetMute", "<Channel>Master</Channel><DesiredMute>${if (on) 1 else 0}</DesiredMute>") }
        _state.update { it.copy(muted = on) }
    }

    override fun close() {
        if (loaded) stop()
        super.close()
    }

    companion object {
        /** "1:02:03.400"; null for "NOT_IMPLEMENTED". */
        internal fun millis(clock: String?): Long? {
            val parts = clock?.substringBefore('.')?.split(':')?.map { it.toLongOrNull() ?: return null }?.takeIf { it.size == 3 } ?: return null
            return (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000
        }
        internal fun clock(ms: Long): String = (ms / 1000).let { s -> "%02d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60) }
    }
}
