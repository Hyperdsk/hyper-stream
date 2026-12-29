package com.lagradost.cloudstream4.desktop.player

import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Protocol
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * A small HTTP server on 127.0.0.1 that sits between the player and the stream host.
 *
 * Extensions return links that only play with specific headers (Referer, Origin, cookies,
 * tokens). Links are routed through this proxy, which adds them and also decrypts streams,
 * downloads over several connections and keeps what was played for going back. HLS playlists are rewritten so every segment, key and
 * variant playlist also goes through the proxy with the same headers.
 *
 * Only listens on the loopback address and only serves urls registered by this app.
 */
object StreamProxy {
    private val sessions = ConcurrentHashMap<String, Map<String, String>>()
    /** Each session's own host, the site its cookies and credentials are for. */
    private val sessionHosts = ConcurrentHashMap<String, String>()

    /** Counts bytes and open connections to the hosts, for [stats]. */
    internal object meter {
        val bytes = AtomicLong()
        val connections = AtomicInteger()
        fun add(n: Int) { bytes.addAndGet(n.toLong()) }
        fun open() { connections.incrementAndGet() }
        fun close() { connections.decrementAndGet() }
    }

    private val _stats = MutableStateFlow(StreamStats())
    val stats: StateFlow<StreamStats> by lazy {
        // Twice a second: speed as a moving average, so the number doesn't jump around
        segmentScope.launch {
            var lastBytes = meter.bytes.get()
            var lastTime = System.nanoTime()
            var speed = 0.0
            while (true) {
                delay(500)
                val now = System.nanoTime()
                val bytes = meter.bytes.get()
                val instant = (bytes - lastBytes) * 1e9 / (now - lastTime).coerceAtLeast(1)
                speed = if (speed == 0.0) instant else speed * 0.6 + instant * 0.4
                lastBytes = bytes
                lastTime = now
                _stats.value = StreamStats(speed.toLong(), meter.connections.get().coerceAtLeast(0), aheadBytes(), bytes, lastStream?.total ?: 0, refusedBy())
            }
        }
        _stats.asStateFlow()
    }

    /** The stream or HLS position the player read last, for the "ahead" figure. */
    @Volatile
    private var lastStream: ParallelStream? = null
    @Volatile
    private var lastSegment: Pair<List<String>, Int>? = null

    private fun aheadBytes(): Long {
        lastStream?.let { return it.aheadBytes() }
        val (order, position) = lastSegment ?: return 0
        var bytes = 0L
        synchronized(segments) {
            for (url in order.drop(position + 1)) {
                val segment = segments[url] ?: break
                if (!segment.isCompleted || segment.isCancelled) break
                bytes += runCatching { segment.getCompleted().bytes.size.toLong() }.getOrDefault(0)
            }
        }
        return bytes
    }

    /** Sessions whose main url is a single video file, streamed over several connections. */
    private val parallelSessions = ConcurrentHashMap.newKeySet<String>()

    /** "session|url" to its stream, or [NoStream] when the host can't do ranges. */
    private val streams = ConcurrentHashMap<String, Any>()
    private object NoStream

    /** What was streamed, for going back in the video. Made for the first video, gone with [clear]. */
    private var seekCache: SeekCache? = null
    private var seekCacheTried = false
    private val seekCacheLock = Any()

    private fun seekCache(): SeekCache? = synchronized(seekCacheLock) {
        if (!seekCacheTried) {
            seekCacheTried = true
            seekCache = SeekCache.create()
        }
        seekCache
    }

    /** A file in [seekCache]: its size, its type and whether the host sends parts of it. */
    private class Kept(val total: Long, val contentType: String?, val ranges: Boolean)

    /** "session|url" to the file as the host described it. */
    private val kept = ConcurrentHashMap<String, Kept>()

    /** For each session's HLS media playlists: segment url to (all segment urls, its position). */
    private val segmentOrder = ConcurrentHashMap<String, ConcurrentHashMap<String, Pair<List<String>, Int>>>()
    /** Each session's first video variant, to learn the real length from (see [fixPlaceholderLength]). */
    private val firstVariant = ConcurrentHashMap<String, String>()
    /** Each session's video length in seconds, once known. */
    private val videoLength = ConcurrentHashMap<String, Double>()
    /** Playlists ("session|url") the host refused (4xx): asking again won't help. */
    private val refused = ConcurrentHashMap.newKeySet<String>()
    /** The last session whose own video playlist was refused, and the host that refused it. */
    @Volatile private var refusedVideo: Pair<String, String>? = null

    /** The host that refused the video, for the player to say so. Only while that source is open: the next one may work. */
    private fun refusedBy(): String? = refusedVideo?.takeIf { (session, _) -> sessions.containsKey(session) }?.second

    /** Sessions whose playlist or manifest is live (no end marker, or a dynamic DASH manifest). */
    private val liveSessions = ConcurrentHashMap.newKeySet<String>()
    /** Each session's audio and subtitle playlists: hosts leave the end marker off those even for films. */
    private val renditionUrls = ConcurrentHashMap<String, MutableSet<String>>()

    /** Whether the stream at [url], a local url from [proxiedUrl], turned out to be live. */
    fun isLive(url: String): Boolean = url.substringAfter("/s/", "").substringBefore('/') in liveSessions

    /** Each encrypted session's ClearKey keys, key id to key (see [Cenc]). */
    private val sessionKeys = ConcurrentHashMap<String, Map<String, ByteArray>>()
    /** Each session's resume point in ms, when it opens at 0 and jumps there (see [resumeAt]). */
    private val resumeAt = ConcurrentHashMap<String, Long>()
    /** Each media playlist (by its first segment) to the position the player read last. */
    private val lastServed = ConcurrentHashMap<String, Int>()
    /** Each session's audio language asked for, by name. */
    private val sessionAudio = ConcurrentHashMap<String, String>()
    /** Each session's audio languages and the one kept (see [keepOneAudio]). */
    private val audioOffered = ConcurrentHashMap<String, Pair<List<String>, String>>()
    /** "session|url" to a playlist fetched ahead (see [warm]). */
    private val playlists = ConcurrentHashMap<String, Deferred<Pair<String, String>?>>()
    private class Segment(val contentType: String?, val bytes: ByteArray)
    private val segmentScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val segmentPermits = Semaphore(16)
    /** Requests open at once for segments and their parts. Fair, so the earliest asked go first. */
    private val partPermits = Semaphore(16)
    private val segments = object : LinkedHashMap<String, Deferred<Segment>>(64, 0.75f, true) {
        // Room for read-ahead on every audio language (8 on Prime Video) without losing the first
        // segments fetched ahead for each track
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Deferred<Segment>>) = size > 120
    }

    /**
     * Separate HTTP/1.1 connections, like the downloader: over HTTP/2 every parallel request
     * would share one connection, and per-connection speed limits are what this gets around.
     */
    private val streamClient by lazy {
        proxyClient.newBuilder()
            // Its own: clear() cancels every call on it, and the shared one also runs extensions,
            // downloads, sync and the updater
            .dispatcher(Dispatcher())
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(48, 2, TimeUnit.MINUTES))
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val connections: Int get() = SettingsStore.state.value.streamConnections
    /** How much of a body to look at to tell whether it's a playlist. */
    private const val PEEK_BYTES = 256L
    /** Files smaller than this (keys, subtitles) aren't kept for going back. */
    private const val KEEP_FROM = 64L * 1024
    /** A single segment this long (a day) is a placeholder, not a real length. */
    private const val PLACEHOLDER_SECONDS = 86_400.0
    /** Segments are fetched in pieces this big, each over its own connection. */
    private const val SEGMENT_PART = 256L * 1024
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    private val server: HttpServer by lazy {
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            executor = Executors.newCachedThreadPool { r -> Thread(r, "stream-proxy").apply { isDaemon = true } }
            createContext("/s/") { exchange ->
                try {
                    handle(exchange)
                } catch (t: Throwable) {
                    // The host only: the path holds the session id and the address with any tokens in it
                    if (t !is PlayerGone) StreamLog.log("couldn't serve a request to ${requestHost(exchange)}: $t")
                    runCatching { exchange.sendResponseHeaders(502, -1) }
                } finally {
                    exchange.close()
                }
            }
            start()
        }
    }

    /**
     * Registers a set of headers and returns the local url the player should open for [url].
     * [parallel]: [url] is a single video file, stream it over several connections.
     */
    fun proxiedUrl(
        url: String,
        referer: String?,
        headers: Map<String, String>,
        parallel: Boolean = false,
        audio: String? = null,
        clearKeys: Map<String, String> = emptyMap(),
    ): String {
        val all = buildMap {
            put("User-Agent", USER_AGENT)
            if (!referer.isNullOrBlank()) put("Referer", referer)
            // Case-insensitive override of the defaults above
            headers.forEach { (k, v) ->
                keys.firstOrNull { it.equals(k, ignoreCase = true) }?.let { remove(it) }
                put(k, v)
            }
            // OkHttp only unzips responses when it picks the encoding itself; with the extension's
            // Accept-Encoding the player would get compressed bytes
            keys.filter { it.equals("Accept-Encoding", ignoreCase = true) }.forEach { remove(it) }
        }
        val session = UUID.randomUUID().toString().replace("-", "")
        sessions[session] = all
        url.toHttpUrlOrNull()?.host?.let { sessionHosts[session] = it }
        if (parallel) parallelSessions += session
        audio?.let { sessionAudio[session] = it }
        Cenc.parseKeys(clearKeys).takeIf { it.isNotEmpty() }?.let { sessionKeys[session] = it }
        return local(session, url)
    }

    /** Bumped by [clear]: requests from before it end instead of fetching anything more. */
    @Volatile
    private var generation = 0

    fun clear() {
        generation++
        // Downloads still running for the closed player: without this its stop waited for them
        streamClient.dispatcher.cancelAll()
        sessions.clear()
        sessionHosts.clear()
        parallelSessions.clear()
        streams.values.forEach { (it as? ParallelStream)?.close() }
        streams.clear()
        segmentOrder.clear()
        firstVariant.clear()
        videoLength.clear()
        refused.clear()
        refusedVideo = null
        _stats.update { it.copy(refusedBy = null) }
        playlists.clear()
        sessionAudio.clear()
        audioOffered.clear()
        lastServed.clear()
        resumeAt.clear()
        sessionKeys.clear()
        liveSessions.clear()
        renditionUrls.clear()
        Cenc.clear()
        synchronized(segments) { segments.clear() }
        lastStream = null
        lastSegment = null
        kept.clear()
        synchronized(seekCacheLock) {
            seekCache?.close()
            seekCache = null
            seekCacheTried = false
        }
    }

    /**
     * Forgets the session of [url], a local url from [proxiedUrl], and frees what it holds: its
     * video streams with their cached chunks and its HLS segments. Other sessions keep playing.
     */
    fun release(url: String) {
        if (!url.startsWith("http://127.0.0.1:")) return
        val session = url.substringAfter("/s/", "").substringBefore('/').takeIf { it.isNotEmpty() } ?: return
        sessions.remove(session)
        // At once, not at the next tick: the source taking over is already loading on screen
        _stats.update { it.copy(refusedBy = refusedBy()) }
        sessionHosts.remove(session)
        parallelSessions -= session
        firstVariant.remove(session)
        videoLength.remove(session)
        playlists.keys.removeIf { it.startsWith("$session|") }
        refused.removeIf { it.startsWith("$session|") }
        sessionAudio.remove(session)
        audioOffered.remove(session)
        resumeAt.remove(session)
        sessionKeys.remove(session)
        liveSessions.remove(session)
        renditionUrls.remove(session)
        Cenc.forget(session)
        streams.keys.filter { it.startsWith("$session|") }.forEach { key ->
            val stream = streams.remove(key) as? ParallelStream ?: return@forEach
            if (lastStream === stream) lastStream = null
            stream.close()
        }
        segmentOrder.remove(session)?.let { index ->
            val last = lastSegment
            if (last != null && index.values.any { it.first === last.first }) lastSegment = null
            synchronized(segments) { index.keys.forEach { segments.remove(it) } }
        }
        kept.keys.removeIf { it.startsWith("$session|") }
        synchronized(seekCacheLock) { seekCache }?.forget { it.startsWith("$session|") }
    }

    /**
     * The session's headers for a request to [target]. A playlist can name segments, keys and ads
     * on any host: they get the Referer, Origin and the rest, which CDNs check, but the cookies and
     * credentials stay with the session's own site ([home]) and its subdomains.
     */
    internal fun headersFor(headers: Map<String, String>, home: String?, target: String): Map<String, String> {
        val host = target.toHttpUrlOrNull()?.host ?: return headers
        if (home == null || sameSite(home, host)) return headers
        return headers.filterKeys { !it.equals("Cookie", ignoreCase = true) && !it.equals("Authorization", ignoreCase = true) }
    }

    /**
     * One site: the same host, or the same registrable domain (cdn.example.com and example.com).
     * By the public suffix list, so a.co.uk and b.co.uk (or two github.io pages) are not one site.
     * Addresses must match.
     */
    internal fun sameSite(a: String, b: String): Boolean {
        if (a.equals(b, ignoreCase = true)) return true
        // IP addresses (with a ':' for IPv6, or ending in a digit) only match themselves
        if (listOf(a, b).any { host -> ':' in host || host.lastOrNull()?.isDigit() != false }) return false
        fun site(host: String) = "https://$host/".toHttpUrlOrNull()?.topPrivateDomain()
        val siteA = site(a) ?: return false
        return siteA.equals(site(b), ignoreCase = true)
    }

    /**
     * A redirect to another site keeps the Cookie header the proxy set (OkHttp only drops
     * Authorization): take both off there, as [headersFor] does for links to other sites.
     * Cookies a cookie jar adds for the new host itself are left alone.
     */
    internal val crossSiteRedirects = Interceptor { chain ->
        val request = chain.request()
        val first = chain.call().request()
        if (request.url.host == first.url.host || sameSite(first.url.host, request.url.host)) return@Interceptor chain.proceed(request)
        chain.proceed(request.newBuilder().apply {
            if (request.header("Cookie") == first.header("Cookie")) removeHeader("Cookie")
            removeHeader("Authorization")
        }.build())
    }

    /** The shared client, with [crossSiteRedirects]. */
    private val proxyClient by lazy { app.baseClient.newBuilder().addNetworkInterceptor(crossSiteRedirects).build() }

    /** The host a proxied request is for, for logs. */
    private fun requestHost(exchange: HttpExchange): String = runCatching {
        StreamLog.host(String(decoder.decode(exchange.requestURI.rawPath.removePrefix("/s/").split('/')[1])))
    }.getOrDefault("?")

    private fun local(session: String, url: String): String {
        // Keep the original file name at the end, so the player can guess the format from it
        val encoded = encoder.encodeToString(url.toByteArray())
        return "http://127.0.0.1:${server.address.port}/s/$session/$encoded/${fileName(url)}"
    }

    private fun fileName(url: String): String =
        runCatching { URI(url).path.substringAfterLast('/') }.getOrNull()
            ?.takeIf { it.isNotBlank() && it.length < 100 }
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?: "media"

    private fun handle(exchange: HttpExchange) {
        val gen = generation
        // /s/{session}/{base64 url}/{name}
        val parts = exchange.requestURI.rawPath.removePrefix("/s/").split('/')
        val session = parts.getOrNull(0)
        val sessionHeaders = session?.let { sessions[it] }
        val original = parts.getOrNull(1)?.let { runCatching { String(decoder.decode(it)) }.getOrNull() }
        // A player resolving a relative path (DASH segments, unrewritten refs) against our url changes
        // the trailing name. Resolve that path against the original url instead.
        val rest = parts.drop(2).joinToString("/")
        val target = if (original != null && rest.isNotEmpty() && rest != fileName(original)) {
            val query = exchange.requestURI.rawQuery?.let { "?$it" } ?: ""
            runCatching { URI(original).resolve(rest + query).toString() }.getOrNull()
        } else original
        if (sessionHeaders == null || target == null || target.toHttpUrlOrNull() == null) {
            exchange.sendResponseHeaders(404, -1)
            return
        }
        val headers = headersFor(sessionHeaders, session?.let { sessionHosts[it] }, target)

        val range = exchange.requestHeaders.getFirst("Range")
        // A playlist fetched ahead by [warm]. Served once only: a live playlist changes
        if (exchange.requestMethod == "GET" && range == null) playlists.remove("$session|$target")?.let { pending ->
            val cached = runBlocking { withTimeoutOrNull(30_000) { pending.await() } }
            if (cached != null) {
                val bytes = rewritePlaylist(cached.second, cached.first, session).toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
                return
            }
        }
        // An encrypted DASH segment: in parallel parts like HLS segments, as one connection gave
        // 200-400 KB/s and each 2 MB, 2 second segment took up to 12 s, so live channels stalled
        val keys = sessionKeys[session]
        if (keys != null && range == null && exchange.requestMethod == "GET" &&
            target.substringBefore('?').substringAfterLast('.').lowercase() in setOf("mp4", "m4s", "m4v", "m4a", "cmfv", "cmfa")
        ) {
            val fetched = runCatching { runBlocking { withTimeout(60_000) { keptOrFetched(session, target, headers) } } }.getOrNull()
            if (fetched != null) {
                val bytes = fetched.bytes.also { Cenc.process(session, it, keys) }
                fetched.contentType?.let { exchange.responseHeaders.set("Content-Type", it) }
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                try { exchange.responseBody.use { it.write(bytes) } } catch (_: IOException) {}
                return
            }
        }
        if (connections > 1 && exchange.requestMethod == "GET") {
            // The seek-bar preview player asks with "?preview": it must not slow the main player
            val lowPriority = exchange.requestURI.rawQuery == "preview"
            if (session in parallelSessions && target == original && serveParallel(exchange, session, target, headers, range, lowPriority)) return
            if (range == null && serveSegment(exchange, session, target, headers)) return
        }

        // The player closed while this waited: nothing more to fetch for it
        if (gen != generation) {
            exchange.sendResponseHeaders(502, -1)
            return
        }
        val request = Request.Builder().url(target).apply {
            headers.forEach { (k, v) -> header(k, v) }
            range?.let { header("Range", it) }
            if (exchange.requestMethod == "HEAD") head()
        }.build()

        // Not for encrypted streams: what's kept of those is as the host sent it, not decrypted
        if (keys == null && exchange.requestMethod == "GET" && serveKept(exchange, request, "$session|$target", range)) return
        meter.open()
        try {
            passThrough(exchange, request, session, "$session|$target")
        } finally {
            meter.close()
        }
    }

    /**
     * Answers from what was streamed before, when the part asked for starts in it. Where that ends,
     * [resume] goes on with the host. False when it has to come from the host.
     */
    private fun serveKept(exchange: HttpExchange, request: Request, key: String, range: String?): Boolean {
        val file = kept[key] ?: return false
        val (start, end) = parseRange(range, file.total) ?: return false
        val cache = seekCache() ?: return false
        // A host that only sends the whole file can't go on from the middle
        if (!cache.holds(key, start, if (file.ranges) start + 1 else end + 1)) return false
        file.contentType?.let { exchange.responseHeaders.set("Content-Type", it) }
        if (file.ranges) exchange.responseHeaders.set("Accept-Ranges", "bytes")
        if (range != null) exchange.responseHeaders.set("Content-Range", "bytes $start-$end/${file.total}")
        exchange.sendResponseHeaders(if (range != null) 206 else 200, end - start + 1)
        exchange.responseBody.use { resume(request, start, end, it, key) }
        return true
    }

    /**
     * Notes the file behind [response] so it can be kept, or null when it can't: a live stream, a
     * manifest that changes, or something small like a key.
     */
    private fun keep(key: String, session: String, response: okhttp3.Response, contentType: String, length: Long?): SeekCache? {
        if (session in liveSessions || length == null || response.code !in setOf(200, 206)) return null
        if (listOf("text/", "xml", "json", "mpegurl").any { contentType.contains(it, ignoreCase = true) }) return null
        val total = if (response.code == 206) response.header("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull() ?: return null else length
        if (total < KEEP_FROM) return null
        val known = kept[key]
        // Another size: the address gives a different file now, so nothing kept of it counts
        if (known != null && known.total != total) seekCache()?.forget { it == key }
        kept[key] = Kept(total, contentType.ifEmpty { null }, response.code == 206 || known?.ranges == true)
        return seekCache()
    }

    private fun passThrough(exchange: HttpExchange, request: Request, session: String, key: String) {
        proxyClient.newCall(request).execute().use { response ->
            val body = response.body
            val contentType = response.header("Content-Type") ?: ""
            val finalUrl = response.request.url.toString()
            val readable = exchange.requestMethod != "HEAD" && response.isSuccessful

            // Hosts also serve playlists as text/plain or octet-stream from urls like "/master?token=..":
            // unless it's clearly video or audio, look at how the body starts
            val media = contentType.startsWith("video/", ignoreCase = true) || contentType.startsWith("audio/", ignoreCase = true)
            val looksLikePlaylist = contentType.contains("mpegurl", ignoreCase = true) ||
                finalUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
                (readable && !media && runCatching { isPlaylist(String(response.peekBody(PEEK_BYTES).bytes(), Charsets.UTF_8)) }.getOrDefault(false))

            // A live DASH manifest: the player mustn't resume a position in it
            if (readable && (contentType.contains("dash", ignoreCase = true) || finalUrl.substringBefore('?').endsWith(".mpd", ignoreCase = true)) &&
                runCatching { String(response.peekBody(64 * 1024).bytes()).contains("type=\"dynamic\"") }.getOrDefault(false)
            ) liveSessions += session

            if (looksLikePlaylist && readable) {
                // A byte order mark would otherwise be taken for part of the first line
                val text = body.string().removePrefix("\uFEFF")
                if (isPlaylist(text)) {
                    val bytes = rewritePlaylist(text, finalUrl, session).toByteArray()
                    exchange.responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl")
                    exchange.sendResponseHeaders(response.code, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                    return
                }
                // Not actually a playlist, pass the text through unchanged
                val bytes = text.toByteArray()
                if (contentType.isNotEmpty()) exchange.responseHeaders.set("Content-Type", contentType)
                exchange.sendResponseHeaders(response.code, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
                return
            }

            // An encrypted stream with its keys: decrypt each MP4 segment before the player sees it
            val keys = sessionKeys[session]
            if (keys != null && readable) {
                val bytes = countedBytes(body.byteStream())
                Cenc.process(session, bytes, keys)
                listOf("Content-Type", "Content-Range", "Accept-Ranges").forEach { name ->
                    response.header(name)?.let { exchange.responseHeaders.set(name, it) }
                }
                exchange.sendResponseHeaders(response.code, bytes.size.toLong().takeIf { it > 0 } ?: -1)
                exchange.responseBody.use { it.write(bytes) }
                return
            }

            listOf("Content-Type", "Content-Range", "Accept-Ranges", "Last-Modified", "ETag").forEach { name ->
                response.header(name)?.let { exchange.responseHeaders.set(name, it) }
            }
            val length = response.header("Content-Length")?.toLongOrNull()
            if (exchange.requestMethod == "HEAD") {
                length?.let { exchange.responseHeaders.set("Content-Length", it.toString()) }
                exchange.sendResponseHeaders(response.code, -1)
                return
            }
            // 0 means chunked when the length is unknown
            exchange.sendResponseHeaders(response.code, length ?: 0)
            // Where this response starts in the file, to pick up from after a drop
            val first = response.header("Content-Range")?.removePrefix("bytes ")?.substringBefore('-')?.toLongOrNull() ?: 0L
            val cache = keep(key, session, response, contentType, length)
            exchange.responseBody.use { out ->
                // Only up to what was streamed before: from there on it's here already
                val stop = if (cache != null && length != null && response.code == 206) cache.nextStretch(key, first, first + length) else Long.MAX_VALUE
                val sent = copy(body.byteStream(), out, cache, key, first, stop)
                if (length != null && response.isSuccessful && sent < length) {
                    response.close()
                    resume(request, first + sent, first + length - 1, out, key.takeIf { cache != null })
                }
            }
        }
    }

    /** Whether [text] starts like an HLS playlist, after any byte order mark and blank space. */
    private fun isPlaylist(text: String): Boolean =
        text.trimStart { it == '\uFEFF' || it.isWhitespace() }.startsWith("#EXTM3U")

    /**
     * Copies [input] to [out] until it ends, reaches [stop] or the host's connection fails, keeping
     * a copy in [cache] under [key]. It starts at [from] in the file. Returns the bytes copied.
     */
    private fun copy(input: java.io.InputStream, out: java.io.OutputStream, cache: SeekCache?, key: String?, from: Long, stop: Long): Long {
        var sent = 0L
        val buffer = ByteArray(64 * 1024)
        input.use {
            while (from + sent < stop) {
                // A failed read is the host's connection: stop and say how far it got. A failed write
                // is the player hanging up, and goes to the caller
                val n = try { it.read(buffer, 0, minOf(buffer.size.toLong(), stop - from - sent).toInt()) } catch (e: IOException) { break }
                if (n < 0) break
                meter.add(n)
                if (key != null) cache?.write(key, from + sent, buffer, 0, n)
                try { out.write(buffer, 0, n) } catch (e: IOException) { throw PlayerGone(e) }
                sent += n
            }
        }
        return sent
    }

    /**
     * The host's connection ended before the whole video was sent, as hosts often do on a long,
     * slowly read file. The player would take that as the end of the video and stop there, so
     * ask again for the rest, from where it stopped, and go on in the same response.
     *
     * What [seekCache] holds under [key] comes from there, and only the gaps from the host.
     */
    private fun resume(original: Request, from: Long, to: Long, out: java.io.OutputStream, key: String?) {
        var position = from
        var failures = 0
        val started = generation
        val cache = key?.let { seekCache() }
        val buffer = ByteArray(64 * 1024)
        while (position <= to) {
            val here = if (cache == null || key == null) 0 else cache.read(key, position, buffer, 0, minOf(buffer.size.toLong(), to - position + 1).toInt())
            if (here > 0) {
                try { out.write(buffer, 0, here) } catch (e: IOException) { throw PlayerGone(e) }
                position += here
                continue
            }
            // The player closed while this played from the disk: nothing more to fetch for it
            if (generation != started) throw IOException("The player closed")
            val stop = if (cache == null || key == null) to + 1 else cache.nextStretch(key, position, to + 1)
            val request = original.newBuilder().header("Range", "bytes=$position-${stop - 1}").build()
            val progressed = runCatching {
                meter.open()
                try {
                    proxyClient.newCall(request).execute().use { r ->
                        val start = r.header("Content-Range")?.removePrefix("bytes ")?.substringBefore('-')?.toLongOrNull()
                        // Only the part asked for will do: the whole file again would scramble the video
                        if (r.code != 206 || start != position) throw IOException("The host answered HTTP ${r.code} from ${start ?: "the start"}")
                        copy(r.body.byteStream(), out, cache, key, position, stop)
                    }
                } finally {
                    meter.close()
                }
            }.getOrElse { e ->
                // The player closed the connection, so there is no one left to send the rest to
                if (e is PlayerGone) throw e
                StreamLog.log("resume at $position failed: $e")
                0L
            }
            position += progressed
            StreamLog.log("host connection resumed at ${position - progressed}, got $progressed bytes")
            if (progressed > 0) failures = 0
            else if (++failures >= 5) throw IOException("The host stopped sending at byte $position")
            else Thread.sleep(500L * failures)
        }
    }

    /** Serves a video file through [ParallelStream]. False when the host can't do ranges. */
    private fun serveParallel(
        exchange: HttpExchange,
        session: String,
        target: String,
        headers: Map<String, String>,
        range: String?,
        lowPriority: Boolean = false,
    ): Boolean {
        val stream = streams.computeIfAbsent("$session|$target") {
            runCatching {
                val probe = Request.Builder().url(target).apply {
                    headers.forEach { (k, v) -> header(k, v) }
                    header("Range", "bytes=0-0")
                }.build()
                streamClient.newCall(probe).execute().use { r ->
                    val total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    val type = r.header("Content-Type")
                    StreamLog.log(
                        "probe ${StreamLog.host(target)} -> HTTP ${r.code} ${r.protocol} type=$type total=$total " +
                            "range=${r.header("Content-Range")} final=${StreamLog.host(r.request.url.toString())}"
                    )
                    // Small files and pages aren't worth splitting
                    if (r.code == 206 && total != null && total >= 4L shl 20 && type?.startsWith("text/") != true) {
                        ParallelStream(streamClient, target, headers, total, type, connections, seekCache(), "$session|$target")
                    } else NoStream
                }
            }.getOrDefault(NoStream)
        } as? ParallelStream ?: run {
            StreamLog.log("request ${range ?: "whole file"} -> one connection (no ranges)")
            return false
        }
        StreamLog.log("request ${range ?: "whole file"}${if (lowPriority) " (preview)" else ""}")

        val total = stream.total
        val (start, end) = parseRange(range, total) ?: run {
            exchange.responseHeaders.set("Content-Range", "bytes */$total")
            exchange.sendResponseHeaders(416, -1)
            return true
        }
        if (!lowPriority) {
            lastStream = stream
            lastSegment = null
        }
        stream.contentType?.let { exchange.responseHeaders.set("Content-Type", it) }
        exchange.responseHeaders.set("Accept-Ranges", "bytes")
        if (range != null) exchange.responseHeaders.set("Content-Range", "bytes $start-$end/$total")
        exchange.sendResponseHeaders(if (range != null) 206 else 200, end - start + 1)
        val t = System.nanoTime()
        try {
            exchange.responseBody.use { stream.serve(start, end, it, lowPriority) }
        } catch (e: IOException) {
            // The player hangs up on every seek; anything else is worth knowing
            if (e.message?.contains("Broken pipe") != true && e.message?.contains("closed") != true) {
                StreamLog.log("request $start- ended after ${(System.nanoTime() - t) / 1_000_000} ms: $e")
            }
        } catch (e: Throwable) {
            StreamLog.log("request $start- failed: $e")
            throw e
        }
        return true
    }

    /** "bytes=a-b", "bytes=a-" or "bytes=-n" to an inclusive range, or null when it's past the end. */
    internal fun parseRange(range: String?, total: Long): Pair<Long, Long>? {
        if (range == null) return 0L to total - 1
        val spec = range.removePrefix("bytes=").substringBefore(',').trim()
        val a = spec.substringBefore('-').trim()
        val b = spec.substringAfter('-', "").trim()
        val (start, end) = when {
            a.isEmpty() -> (total - (b.toLongOrNull() ?: return null)).coerceAtLeast(0) to total - 1
            else -> (a.toLongOrNull() ?: return null) to (b.toLongOrNull()?.coerceAtMost(total - 1) ?: (total - 1))
        }
        return if (start in 0..end && start < total) start to end else null
    }

    /**
     * Serves an HLS segment, fetching the next few in parallel while the player plays this one.
     * False when [target] isn't a known segment or fetching failed, so it goes the normal way.
     */
    private fun serveSegment(exchange: HttpExchange, session: String, target: String, headers: Map<String, String>): Boolean {
        val (order, position) = segmentOrder[session]?.get(target) ?: return false
        lastSegment = order to position
        lastStream = null
        // Read-ahead waits until the segment the player wants has arrived: hosts cap the total
        // speed too (about 3 MB/s on Prime Video), and sharing it made that segment the slowest
        val wanted = segment(session, target, headers)
        // Far ahead only while the player reads in order: it may read segment 0, then jump to where
        // it resumes, and 37 MB fetched after segment 0 made that jump wait
        val previous = lastServed.put(order.first(), position)
        val ahead = if (previous != null && position - previous in 0..1) (connections / 2).coerceIn(2, 8) else 1
        val next = order.subList(position + 1, minOf(order.size, position + 1 + ahead)).toList()
        // Not once the player has closed (clear() cancels the fetch) or the fetch failed
        val started = generation
        // Each with its own headers: the next segment can be on another site (ads, a second CDN),
        // which mustn't get this one's cookies
        val base = sessions[session]
        wanted.invokeOnCompletion { cause ->
            if (cause == null && generation == started) next.forEach { url -> segment(session, url, base?.let { headersFor(it, sessionHosts[session], url) } ?: headers) }
        }
        val segment = try {
            runBlocking { withTimeout(60_000) { wanted.await() } }
        } catch (_: Throwable) {
            synchronized(segments) { segments.remove(target) }
            return false
        }
        // Encrypted HLS (fMP4 with SAMPLE-AES-CTR): a decrypted copy, the cached bytes stay as fetched
        val bytes = sessionKeys[session]?.let { keys -> segment.bytes.copyOf().also { Cenc.process(session, it, keys) } } ?: segment.bytes
        segment.contentType?.let { exchange.responseHeaders.set("Content-Type", it) }
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        try {
            exchange.responseBody.use { it.write(bytes) }
        } catch (_: IOException) {
        }
        return true
    }

    private fun segment(session: String, url: String, headers: Map<String, String>): Deferred<Segment> = synchronized(segments) {
        segments.getOrPut(url) { segmentScope.async { segmentPermits.withPermit { keptOrFetched(session, url, headers) } } }
    }

    /** A segment as it was streamed before, or from the host. */
    private suspend fun keptOrFetched(session: String, url: String, headers: Map<String, String>): Segment {
        // Live segments don't come back
        if (session in liveSessions) return fetchSegment(url, headers)
        val key = "$session|$url"
        kept[key]?.let { file -> seekCache()?.readFully(key, 0, file.total)?.let { return Segment(file.contentType, it) } }
        val started = generation
        val segment = fetchSegment(url, headers)
        if (generation == started && sessions.containsKey(session) && segment.bytes.isNotEmpty()) {
            seekCache()?.write(key, 0, segment.bytes, 0, segment.bytes.size)
            kept[key] = Kept(segment.bytes.size.toLong(), segment.contentType, ranges = kept[key]?.ranges == true)
        }
        return segment
    }

    private fun countedBytes(input: java.io.InputStream): ByteArray = input.use {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            meter.add(n)
            out.write(buffer, 0, n)
        }
        out.toByteArray()
    }

    private suspend fun fetchSegment(url: String, headers: Map<String, String>): Segment {
        val gen = generation
        var attempt = 0
        while (true) {
            try {
                val started = System.nanoTime()
                // The last try asks for it whole, for hosts that mishandle ranges
                val segment = if (attempt < 2) fetchInParts(url, headers) else get(url, headers, null).let { Segment(it.contentType, it.bytes) }
                StreamLog.log("segment ${segment.bytes.size / 1024} KB in ${(System.nanoTime() - started) / 1_000_000} ms")
                return segment
            } catch (e: IOException) {
                // Cancelled by clear(): no retries
                if (gen != generation) throw e
                StreamLog.log("segment attempt ${attempt + 1} failed: $e")
                if (++attempt >= 3) throw e
                kotlinx.coroutines.delay(500L * attempt)
            }
        }
    }

    private class Part(val code: Int, val contentType: String?, val contentRange: String?, val bytes: ByteArray)

    /** One request, under [partPermits] so parallel parts don't flood the host. */
    private suspend fun get(url: String, headers: Map<String, String>, range: String?): Part = partPermits.withPermit {
        val request = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            range?.let { header("Range", it) }
        }.build()
        meter.open()
        try {
            streamClient.newCall(request).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                Part(r.code, r.header("Content-Type"), r.header("Content-Range"), countedBytes(r.body.byteStream()))
            }
        } finally {
            meter.close()
        }
    }

    /**
     * Fetches a segment in [SEGMENT_PART] pieces over several connections at once: hosts cap each
     * connection (330 KB/s on Prime Video), so one request for a 1080p segment took 14 seconds.
     */
    private suspend fun fetchInParts(url: String, headers: Map<String, String>): Segment = coroutineScope {
        val first = get(url, headers, "bytes=0-${SEGMENT_PART - 1}")
        // 200: the host ignores ranges and sent the whole segment
        if (first.code != 206) return@coroutineScope Segment(first.contentType, first.bytes)
        val total = first.contentRange?.takeIf { it.startsWith("bytes 0-") }?.substringAfterLast('/')?.toLongOrNull()
            ?: throw IOException("Unusable Content-Range: ${first.contentRange}")
        if (first.bytes.size.toLong() != minOf(SEGMENT_PART, total)) throw IOException("First part was ${first.bytes.size} bytes")
        val rest = (SEGMENT_PART until total step SEGMENT_PART).map { start ->
            async {
                val end = minOf(start + SEGMENT_PART, total) - 1
                val part = get(url, headers, "bytes=$start-$end")
                // Only the bytes asked for will do: anything else would scramble the video
                if (part.code != 206 || part.contentRange?.startsWith("bytes $start-") != true || part.bytes.size.toLong() != end - start + 1)
                    throw IOException("Part $start-$end came back as ${part.code} ${part.contentRange}, ${part.bytes.size} bytes")
                part.bytes
            }
        }.awaitAll()
        val out = java.io.ByteArrayOutputStream(total.toInt())
        out.write(first.bytes)
        rest.forEach { out.write(it) }
        Segment(first.contentType, out.toByteArray())
    }

    /** Writing to the player failed: it closed the connection, by seeking or stopping. */
    private class PlayerGone(cause: IOException) : IOException(cause)

    private val uriAttribute = Regex("URI=\"([^\"]+)\"")

    private val extinf = Regex("#EXTINF:\\s*([0-9.]+)")

    /**
     * Prime Video's subtitle playlists are one segment of "#EXTINF:99999". A player takes the longest
     * track as the video's length, so the movie became 27 hours long: the seek bar landed past the
     * end and resuming there never started. Such a segment gets the video's real length instead.
     */
    private fun fixPlaceholderLength(text: String, session: String): String {
        val durations = extinf.findAll(text).map { it.groupValues[1].toDoubleOrNull() ?: 0.0 }.toList()
        if (durations.size != 1 || durations[0] < PLACEHOLDER_SECONDS) return text
        val length = firstVariant[session]?.let { mediaLength(session, it) } ?: return text
        return extinf.replace(text) { "#EXTINF:%.3f".format(java.util.Locale.ROOT, length) }
    }

    /** The total length of the media playlist at [url], or null when it can't be read. */
    private fun mediaLength(session: String, url: String): Double? {
        videoLength[session]?.let { return it }
        if ("$session|$url" in refused) return null
        // Hosts time out often (Connect timed out): one failed fetch left the movie 27 hours long
        repeat(3) { attempt ->
            val text = runBlocking { playlist(session, url).await() }?.second
            if (text != null) {
                return extinf.findAll(text).sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
                    .takeIf { it > 0 && it < PLACEHOLDER_SECONDS }?.also { videoLength[session] = it }
            }
            playlists.remove("$session|$url")
            videoLength[session]?.let { return it }
            // Refused (403 on blocked hosts): retrying held up every subtitle track for 6 s, so the
            // video's own playlist was asked for 50 s late, after the player had given up
            if ("$session|$url" in refused) return null
            Thread.sleep(1_000L * (attempt + 1))
        }
        return null
    }

    /** A playlist of [session] as (its final url, its text), fetched once and shared. */
    private fun playlist(session: String, url: String): Deferred<Pair<String, String>?> = playlists.getOrPut("$session|$url") {
        segmentScope.async {
            runCatching {
                val headers = headersFor(sessions[session] ?: return@async null, sessionHosts[session], url)
                val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
                meter.open()
                try {
                    proxyClient.newCall(request).execute().use { r ->
                        if (!r.isSuccessful) {
                            // 403, 404...: the host said no. 5xx is often a passing overload, retried
                            if (r.code in 400..499) {
                                refused += "$session|$url"
                                if (firstVariant[session] == url) refusedVideo = session to r.request.url.host
                                StreamLog.log("playlist refused by ${r.request.url.host}: HTTP ${r.code}")
                            }
                            return@async null
                        }
                        r.request.url.toString() to r.body.string().removePrefix("﻿")
                    }
                } finally {
                    meter.close()
                }
            }.getOrNull()?.takeIf { isPlaylist(it.second) }
        }
    }

    /** Tells the proxy the stream at [url] (from [proxiedUrl]) will be jumped to [ms] once it plays. */
    fun resumeAt(url: String, ms: Long) {
        url.substringAfter("/s/", "").substringBefore('/').takeIf { it.isNotEmpty() }?.let { resumeAt[it] = ms }
    }

    /** The segment of a media playlist playing at [seconds] and the one after it, as absolute urls. */
    internal fun segmentsAt(text: String, playlistUrl: String, seconds: Double): List<String> {
        val base = playlistUrl.toHttpUrlOrNull() ?: return emptyList()
        var elapsed = 0.0
        var duration = 0.0
        val uris = mutableListOf<Pair<Double, String>>()
        text.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("#EXTINF:") -> duration = line.removePrefix("#EXTINF:").substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                line.isNotEmpty() && !line.startsWith("#") -> {
                    base.resolve(line)?.let { uris += elapsed to it.toString() }
                    elapsed += duration
                }
            }
        }
        val at = uris.indexOfLast { it.first <= seconds }.takeIf { it >= 0 } ?: return emptyList()
        return uris.drop(at).take(2).map { it.second }
    }

    /**
     * Fetches every track's playlist and first segment at once. The player opens the tracks one after
     * another, and with 8 audio languages and 5 subtitles at about a second per request, the
     * video started 25 seconds late. Now those requests are answered from memory.
     */
    private fun warm(session: String, urls: List<String>) {
        val sessionHeaders = sessions[session] ?: return
        urls.distinct().forEach { url ->
            val pending = playlist(session, url)
            segmentScope.launch {
                val (final, text) = pending.await() ?: return@launch
                // Registers its segment order, so the segment below is served from memory
                rewritePlaylist(text, final, session)
                val first = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return@launch
                val segmentUrl = final.toHttpUrlOrNull()?.resolve(first)?.toString() ?: return@launch
                segment(session, segmentUrl, headersFor(sessionHeaders, sessionHosts[session], segmentUrl))
                // A resume: the player opens at 0 and jumps there (MpvPlayer.open), so the
                // segments it jumps to are fetched now too, instead of after the jump
                resumeAt[session]?.let { ms ->
                    segmentsAt(text, final, ms / 1000.0).forEach { segment(session, it, headersFor(sessionHeaders, sessionHosts[session], it)) }
                }
            }
        }
    }

    /** The audio languages of the stream at [url], a local url from [proxiedUrl], when only one was kept. */
    fun audioChoices(url: String): Pair<List<String>, String>? =
        audioOffered[url.substringAfter("/s/", "").substringBefore('/')]

    private fun attribute(line: String, name: String): String? =
        Regex("(?:^|[:,])$name=(\"[^\"]*\"|[^,]*)").find(line)?.groupValues?.get(1)?.trim('"')

    /**
     * A master playlist with several audio languages keeps only one per group: a player may
     * download every language it's given (8 on Prime Video), and the video never started. The one kept is
     * the session's choice, else the language last picked, else the stream's default.
     */
    private fun keepOneAudio(text: String, session: String): String {
        if (!text.contains("#EXT-X-STREAM-INF")) return text
        val audio = text.lines().filter { line ->
            line.trim().startsWith("#EXT-X-MEDIA:") && attribute(line, "TYPE") == "AUDIO" && attribute(line, "URI") != null
        }
        val groups = audio.groupBy { attribute(it, "GROUP-ID") }
        if (groups.values.none { it.size > 1 }) return text
        fun name(line: String) = attribute(line, "NAME") ?: attribute(line, "LANGUAGE") ?: "Audio"
        val wanted = sessionAudio[session]
        val language = SettingsStore.state.value.audioLanguage
        val kept = groups.values.map { lines ->
            lines.firstOrNull { name(it) == wanted }
                ?: language?.let { l -> lines.firstOrNull { l in name(it).lowercase() } }
                ?: lines.firstOrNull { attribute(it, "DEFAULT") == "YES" }
                ?: lines.first()
        }.toSet()
        audioOffered[session] = audio.map(::name).distinct() to name(kept.first())
        return text.lines().filter { it !in audio || it in kept }.joinToString("\n")
    }

    /**
     * A master playlist with several qualities keeps only the best. A player may start on a lower one,
     * which nothing had fetched ahead, then switch up: with VLC, frames came too late and the picture
     * stayed black for 30 seconds while the sound played.
     */
    private fun keepBestVariant(text: String): String {
        val lines = text.lines()
        val variants = lines.indices.filter { lines[it].trim().startsWith("#EXT-X-STREAM-INF") }
        if (variants.size < 2) return text
        val best = variants.maxBy { attribute(lines[it], "BANDWIDTH")?.toLongOrNull() ?: 0L }
        // Each variant is its tag and the uri line after it
        val dropped = variants.filter { it != best }.flatMap { i ->
            listOf(i) + ((i + 1)..lines.lastIndex).firstOrNull { lines[it].isNotBlank() && !lines[it].trim().startsWith("#") }.let { listOfNotNull(it) }
        }.toSet()
        return lines.filterIndexed { i, _ -> i !in dropped }.joinToString("\n")
    }

    /** Points every uri in the playlist at this proxy, resolved against the playlist's own url. */
    internal fun rewritePlaylist(original: String, playlistUrl: String, session: String): String {
        val text = keepOneAudio(keepBestVariant(original), session)
        val base = playlistUrl.toHttpUrlOrNull()
        // OkHttp's parser, as java.net.URI rejects characters hosts do use, like the brackets in
        // "hi-in.[CC].m3u8", and a single bad line would fail the whole playlist
        fun absolute(ref: String): String? = base?.resolve(ref.trim())?.toString()
            ?: runCatching { URI(playlistUrl).resolve(ref.trim()).toString() }.getOrNull()
        fun resolve(ref: String): String = absolute(ref)?.let { local(session, it) } ?: ref

        // A master playlist: remember the first variant, whose length is the video's, and fetch
        // every track's playlist ahead
        if (text.contains("#EXT-X-STREAM-INF")) {
            val lines = text.lineSequence().map { it.trim() }.toList()
            val variants = lines.filterIndexed { i, line ->
                line.isNotEmpty() && !line.startsWith("#") && lines.getOrNull(i - 1)?.startsWith("#EXT-X-STREAM-INF") == true
            }.mapNotNull { absolute(it) }
            variants.firstOrNull()?.let { firstVariant.putIfAbsent(session, it) }
            val renditions = lines.filter { it.startsWith("#EXT-X-MEDIA:") }
                .mapNotNull { uriAttribute.find(it)?.groupValues?.get(1) }.mapNotNull { absolute(it) }
            // The first variant only: the player starts there, and the others would waste the bandwidth
            renditionUrls.getOrPut(session) { ConcurrentHashMap.newKeySet() } += renditions
            warm(session, variants.take(1) + renditions)
        }

        // A media playlist: remember the segment order, for fetching ahead
        if (text.contains("#EXTINF")) {
            // No end marker: a live stream, still growing
            // Only the video's own playlist says so: a subtitle or audio track without the marker is
            // common in films, and taking it for live dropped the resume point and saved progress
            val track = playlistUrl in renditionUrls[session].orEmpty() ||
                text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                    .all { it.substringBefore('?').let { u -> u.endsWith(".vtt", true) || u.endsWith(".webvtt", true) || u.endsWith(".srt", true) } }
            if (!text.contains("#EXT-X-ENDLIST") && !track) liveSessions += session
            val order = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                .mapNotNull { absolute(it) }.toList()
            val index = segmentOrder.getOrPut(session) { ConcurrentHashMap() }
            order.forEachIndexed { i, url -> index[url] = order to i }
            // A real track's length, noted on the way through: the subtitle fix needs no fetch then
            if (order.size > 1) {
                extinf.findAll(text).sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
                    .takeIf { it > 0 && it < PLACEHOLDER_SECONDS }?.let { total -> videoLength.merge(session, total) { a, b -> maxOf(a, b) } }
            }
        }

        return fixPlaceholderLength(text, session).lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> uriAttribute.replace(line) { m ->
                    val ref = m.groupValues[1]
                    // Data uris and unsupported key schemes stay as they are
                    if (ref.startsWith("data:") || ref.startsWith("skd:")) m.value
                    else "URI=\"${resolve(ref)}\""
                }

                else -> resolve(trimmed)
            }
        }
    }
}
