package com.lagradost.cloudstream4.desktop.cast

import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.player.StreamSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hands a video to a TV: links need headers that a TV can't send, and downloads are files here.
 * Listens on the network only while something is cast, and gives out only what was shared, at
 * addresses that can't be guessed.
 */
internal class CastRelay(address: InetAddress, private val client: OkHttpClient = app.baseClient) : Closeable {
    private class Shared(val url: String, val headers: Map<String, String>, val type: String?, val text: ByteArray? = null)

    private val server = ServerSocket(0, 50, address)
    private val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val shared = ConcurrentHashMap<String, Shared>()
    /** A live playlist names the same segments again and again. */
    private val known = ConcurrentHashMap<String, String>()
    private val count = AtomicInteger()
    private val threads = Executors.newCachedThreadPool { Thread(it, "cast-relay").apply { isDaemon = true } }
    private val upstream = client.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).readTimeout(30, TimeUnit.SECONDS).cache(null).build()

    init {
        threads.execute {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: continue
                runCatching { threads.execute { socket.use { runCatching { answer(it) } } } }
            }
        }
    }

    fun share(source: StreamSource): String = add(Shared(source.url, source.headers, source.mimeType))
    fun share(text: String, type: String): String = add(Shared("", emptyMap(), type, text.toByteArray()))

    private fun add(what: Shared): String {
        val id = if (what.text != null) null else known["${what.url} ${what.type}"]
        val name = id ?: "${count.incrementAndGet()}${extension(what)}".also {
            shared[it] = what
            if (what.text == null) known["${what.url} ${what.type}"] = it
        }
        return "http://${server.inetAddress.hostAddress}:${server.localPort}/$secret/$name"
    }

    /** Some TVs go by the name. */
    private fun extension(what: Shared): String = when (what.type) {
        StreamSource.HLS -> ".m3u8"
        VTT -> ".vtt"
        else -> what.url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it in TYPES }?.let { ".$it" } ?: if (what.type == SEGMENT) ".ts" else ".mp4"
    }

    private fun answer(socket: Socket) {
        socket.soTimeout = 15_000
        val input = BufferedInputStream(socket.getInputStream())
        val (method, path) = line(input).split(' ').let { it.getOrNull(0).orEmpty() to it.getOrNull(1).orEmpty() }
        val asked = generateSequence { line(input).takeIf { it.isNotEmpty() } }.take(100).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val out = socket.getOutputStream()
        val what = shared[path.substringBefore('?').removePrefix("/$secret/")].takeIf { path.startsWith("/$secret/") }
        when {
            method == "OPTIONS" -> head(out, "204 No Content", emptyMap())
            method != "GET" && method != "HEAD" -> head(out, "405 Method Not Allowed", emptyMap())
            what == null -> head(out, "404 Not Found", emptyMap())
            what.text != null -> send(out, what.text, what.type!!, method)
            what.url.startsWith("file:") -> file(out, File(java.net.URI(what.url)), asked["range"], method)
            else -> relay(out, what, asked["range"], method)
        }
        out.flush()
    }

    private fun line(input: InputStream): String {
        val line = StringBuilder()
        while (line.length < 8_192) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) line.append(c.toChar())
        }
        return line.toString()
    }

    private fun head(out: OutputStream, status: String, headers: Map<String, String?>) {
        // A Chromecast plays playlists as a web page does: only what says others may read it
        val all = headers + mapOf(
            "Access-Control-Allow-Origin" to "*", "Access-Control-Allow-Headers" to "Range, Content-Type", "Access-Control-Expose-Headers" to "Content-Length, Content-Range",
            // What DLNA TVs ask before they let anyone seek
            "transferMode.dlna.org" to "Streaming", "contentFeatures.dlna.org" to DLNA_FEATURES, "Connection" to "close",
        )
        out.write("HTTP/1.1 $status\r\n${all.filterValues { it != null }.map { "${it.key}: ${it.value}\r\n" }.joinToString("")}\r\n".toByteArray())
    }

    private fun send(out: OutputStream, body: ByteArray, type: String, method: String) {
        head(out, "200 OK", mapOf("Content-Type" to type, "Content-Length" to "${body.size}"))
        if (method == "GET") out.write(body)
    }

    private fun file(out: OutputStream, file: File, range: String?, method: String) {
        if (!file.isFile) return head(out, "404 Not Found", emptyMap())
        val size = file.length()
        val match = range?.let { Regex("bytes=(\\d*)-(\\d*)").matchEntire(it) }
        val (first, last) = match?.destructured?.let { (a, b) -> if (a.isEmpty()) (size - (b.toLongOrNull() ?: 0)).coerceAtLeast(0) to size - 1 else a.toLong() to (b.toLongOrNull() ?: (size - 1)).coerceAtMost(size - 1) } ?: (0L to size - 1)
        if (first > last) return head(out, "416 Range Not Satisfiable", mapOf("Content-Range" to "bytes */$size"))
        head(
            out, if (match != null) "206 Partial Content" else "200 OK",
            mapOf("Content-Type" to typeOf(file.name, null), "Content-Length" to "${last - first + 1}", "Accept-Ranges" to "bytes", "Content-Range" to if (match != null) "bytes $first-$last/$size" else null),
        )
        if (method == "GET") RandomAccessFile(file, "r").use { f ->
            f.seek(first)
            val buffer = ByteArray(64 * 1024)
            var left = last - first + 1
            while (left > 0) {
                val read = f.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (read < 0) break
                out.write(buffer, 0, read)
                left -= read
            }
        }
    }

    private fun relay(out: OutputStream, what: Shared, range: String?, method: String) {
        val request = Request.Builder().url(what.url).apply {
            what.headers.forEach { (k, v) -> header(k, v) }
            // A playlist is read whole, to change the addresses in it
            if (range != null && what.type != StreamSource.HLS) header("Range", range)
        }.build()
        upstream.newCall(request).execute().use { answer ->
            val said = answer.header("Content-Type").orEmpty()
            val final = answer.request.url
            if (answer.isSuccessful && (what.type == StreamSource.HLS || "mpegurl" in said.lowercase() || final.encodedPath.endsWith(".m3u8"))) {
                return send(out, playlist(answer.body.string(), final.toString(), what.headers).toByteArray(), StreamSource.HLS, method)
            }
            head(
                out, "${answer.code} ${answer.message.ifEmpty { "Answer" }}",
                mapOf(
                    "Content-Type" to if (what.type == SEGMENT) segmentType(what.url, said) else typeOf(final.encodedPath, said), "Content-Length" to answer.header("Content-Length"),
                    "Content-Range" to answer.header("Content-Range"), "Accept-Ranges" to (answer.header("Accept-Ranges") ?: "bytes".takeIf { answer.code == 206 }),
                ),
            )
            if (method == "GET") answer.body.byteStream().copyTo(out, 64 * 1024)
        }
    }

    /** The playlist with every address in it leading here. */
    internal fun playlist(text: String, at: String, headers: Map<String, String>): String {
        val base = at.toHttpUrlOrNull() ?: return text
        var inner = false
        fun here(address: String, type: String): String = base.resolve(address.trim())?.let { add(Shared(it.toString(), headers, type)) } ?: address
        return text.lineSequence().joinToString("\n") { line ->
            when {
                line.isBlank() -> line
                line.startsWith("#") -> {
                    // The line after it is a playlist, as other languages' are
                    inner = line.startsWith("#EXT-X-STREAM-INF") || inner && line.startsWith("#")
                    val type = if (line.startsWith("#EXT-X-MEDIA") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF")) StreamSource.HLS else SEGMENT
                    line.replace(Regex("URI=\"([^\"]+)\"")) { m -> if (m.groupValues[1].startsWith("data:")) m.value else "URI=\"${here(m.groupValues[1], type)}\"" }
                }
                else -> here(line, if (inner) StreamSource.HLS else SEGMENT).also { inner = false }
            }
        }
    }

    /** Hosts disguise segments as pictures and pages; a Chromecast believes them. */
    private fun segmentType(url: String, said: String): String = when {
        said.startsWith("video/") || said.startsWith("audio/") || said.startsWith("text/vtt") -> said
        url.substringBefore('?').endsWith(".m4s") || url.substringBefore('?').endsWith(".mp4") -> "video/mp4"
        url.substringBefore('?').endsWith(".key") -> "application/octet-stream"
        else -> "video/mp2t"
    }

    override fun close() {
        runCatching { server.close() }
        threads.shutdownNow()
    }

    companion object {
        const val VTT = "text/vtt"
        private const val SEGMENT = "segment"
        private const val DLNA_FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        private val TYPES = mapOf("mp4" to "video/mp4", "m4v" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm", "ts" to "video/mp2t", "avi" to "video/x-msvideo", "mov" to "video/quicktime")

        internal fun typeOf(name: String, said: String?): String =
            said?.takeIf { it.startsWith("video/") || it.startsWith("audio/") } ?: TYPES[name.substringAfterLast('.', "").lowercase()] ?: "video/mp4"
    }
}
