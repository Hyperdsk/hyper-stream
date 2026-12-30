package com.lagradost.cloudstream4.desktop.sync

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import com.lagradost.cloudstream4.desktop.party.RoomConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * Watch together rooms over Supabase Realtime: one channel per room, with its "broadcast" for the
 * messages and "presence" for who is here. Nothing is stored and no sign-in is needed. Speaks the
 * websocket's own protocol (Phoenix channels), as the rest of sync does without an SDK.
 */
class RoomSocket(private val client: OkHttpClient = app.baseClient) : RoomConnection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private var socket: WebSocket? = null
    private var joined = false
    private var left = false
    private var tries = 0
    private var beat: Job? = null
    private var retry: Job? = null
    private var ref = 0

    private lateinit var topic: String
    private lateinit var me: String
    private lateinit var about: String
    private lateinit var listener: RoomConnection.Listener

    /** Each person's connections: one that comes back joins again before its old one is dropped. */
    private val people = linkedMapOf<String, MutableMap<String, String>>()

    override fun join(topic: String, me: String, about: String, listener: RoomConnection.Listener) {
        this.topic = "realtime:room-$topic"
        this.me = me
        this.about = about
        this.listener = listener
        connect()
    }

    private fun connect() {
        val url = "${SyncConfig.URL}/realtime/v1/websocket?apikey=${SyncConfig.KEY}&vsn=1.0.0"
        val patient = client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).callTimeout(0, TimeUnit.MILLISECONDS)
            .connectTimeout(15, TimeUnit.SECONDS).cache(null).build()
        synchronized(lock) {
            if (left) return
            people.clear()
            joined = false
            socket = patient.newWebSocket(Request.Builder().url(url).build(), Events())
        }
    }

    private fun push(socket: WebSocket, event: String, payload: Any, topic: String = this.topic): Boolean {
        val number = synchronized(lock) { ++ref }
        return socket.send(jsonMapper.writeValueAsString(mapOf("topic" to topic, "event" to event, "payload" to payload, "ref" to "$number", "join_ref" to "1")))
    }

    override fun send(text: String): Boolean {
        val open = synchronized(lock) { socket?.takeIf { joined } } ?: return false
        return push(open, "broadcast", mapOf("type" to "broadcast", "event" to "m", "payload" to mapOf("d" to text)))
    }

    override fun leave() {
        val open = synchronized(lock) {
            if (left) return
            left = true
            socket.also { socket = null }
        }
        // Closing tells the others at once; without it they'd find out after a minute
        open?.let {
            push(it, "phx_leave", emptyMap<String, Any>())
            it.close(1000, null)
        }
        scope.cancel()
    }

    /** The connection ended: try again, a little later each time. */
    private fun dropped(from: WebSocket) {
        val wasJoined = synchronized(lock) {
            if (left || socket !== from) return
            socket = null
            joined.also { joined = false }
        }
        from.cancel()
        beat?.cancel()
        if (wasJoined) listener.lost()
        val wait = (1_000L shl tries.coerceAtMost(4)).coerceAtMost(15_000)
        tries++
        retry?.cancel()
        retry = scope.launch {
            delay(wait + (0..500).random())
            connect()
        }
    }

    private inner class Events : WebSocketListener() {
        /** Whether the server answered the last heartbeat. */
        @Volatile private var answered = true

        override fun onOpen(webSocket: WebSocket, response: Response) {
            push(webSocket, "phx_join", mapOf("config" to mapOf(
                "broadcast" to mapOf("ack" to false, "self" to false),
                "presence" to mapOf("enabled" to true, "key" to me),
                "private" to false,
            )))
            beat?.cancel()
            beat = scope.launch {
                while (true) {
                    delay(20_000)
                    // A connection that died without a word (Wi-Fi gone, laptop asleep)
                    if (!answered) return@launch dropped(webSocket)
                    answered = false
                    push(webSocket, "heartbeat", emptyMap<String, Any>(), topic = "phoenix")
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (synchronized(lock) { left || socket !== webSocket }) return
            val message = runCatching { jsonMapper.readTree(text) }.getOrNull() ?: return
            answered = true
            if (message.path("topic").asText() != topic) return
            val payload = message.path("payload")
            when (message.path("event").asText()) {
                "phx_reply" -> if (!joined) joinAnswered(webSocket, payload)
                "broadcast" -> payload.path("payload").path("d").takeIf { it.isTextual }?.let { listener.received(it.asText()) }
                "presence_state" -> {
                    synchronized(lock) { people.clear(); add(payload) }
                    tellWhoIsHere()
                }
                "presence_diff" -> {
                    synchronized(lock) {
                        add(payload.path("joins"))
                        payload.path("leaves").fields().forEach { (id, entry) ->
                            val connections = people[id] ?: return@forEach
                            entry.path("metas").forEach { connections -= it.path("phx_ref").asText() }
                            if (connections.isEmpty()) people -= id
                        }
                    }
                    tellWhoIsHere()
                }
                // The server closed the channel, not the connection: joining again needs a new one
                "phx_error", "phx_close" -> dropped(webSocket)
            }
        }

        private fun joinAnswered(webSocket: WebSocket, payload: JsonNode) {
            if (payload.path("status").asText() == "ok") {
                synchronized(lock) { joined = true }
                tries = 0
                push(webSocket, "presence", mapOf("type" to "presence", "event" to "track", "payload" to mapOf("d" to about)))
                listener.connected()
                return
            }
            val reason = payload.path("response").path("reason").asText()
            System.err.println("Room: join refused: $reason")
            // Too many people on the server at once: it may have room in a moment
            if (tries < 3) return dropped(webSocket)
            leave()
            listener.failed(if ("limit" in reason.lowercase() || "TooMany" in reason) "Too many people are using rooms right now. Try again in a few minutes." else "The room server refused the connection.")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = dropped(webSocket)
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dropped(webSocket)
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = dropped(webSocket)
    }

    private fun add(joins: JsonNode) = joins.fields().forEach { (id, entry) ->
        val connections = people.getOrPut(id) { linkedMapOf() }
        entry.path("metas").forEach { connections[it.path("phx_ref").asText()] = it.path("d").asText() }
    }

    private fun tellWhoIsHere() = listener.here(synchronized(lock) { people.mapValues { it.value.values.lastOrNull().orEmpty() } })
}
