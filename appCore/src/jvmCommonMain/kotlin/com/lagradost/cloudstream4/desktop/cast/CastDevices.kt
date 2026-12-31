package com.lagradost.cloudstream4.desktop.cast

import com.lagradost.cloudstream3.app
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** A TV on this network that a video can be sent to. */
sealed interface CastDevice {
    val name: String
    val address: InetAddress

    data class Chromecast(override val name: String, override val address: InetAddress, val port: Int) : CastDevice

    /** A smart TV or box that takes videos over DLNA. [transport] plays, [rendering] has the volume. */
    data class Dlna(override val name: String, override val address: InetAddress, val transport: String, val rendering: String?) : CastDevice
}

/** Asks the network who can play videos. The answers come back to the question's own port, so nothing listens for others'. */
object CastDevices {
    private const val CAST = "_googlecast._tcp.local"
    private val MDNS = InetSocketAddress("224.0.0.251", 5353)
    private val SSDP = InetSocketAddress("239.255.255.250", 1900)
    private const val RENDERER = "urn:schemas-upnp-org:service:AVTransport:1"

    /** Every device as it answers, asked again every few seconds for as long as this is collected. */
    fun search(): Flow<CastDevice> = channelFlow {
        // On each network the device is in: the system would pick one, and it can be a VPN
        for (from in addresses()) {
            launch { ask(from, MDNS, question()) { packet -> chromecast(packet.data.copyOf(packet.length), packet.address)?.let { send(it) } } }
            launch {
                val asked = HashSet<String>()
                ask(from, SSDP, "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $RENDERER\r\n\r\n".toByteArray()) { packet ->
                    val at = location(String(packet.data, 0, packet.length)) ?: return@ask
                    // Only the device's own description: anything on the network can answer
                    if (at.toHttpUrlOrNull()?.host == packet.address.hostAddress && asked.add(at)) launch {
                        runCatching { app.get(at, timeout = 5).text }.getOrNull()?.let { dlna(it, at, packet.address) }?.let { send(it) } ?: asked.remove(at)
                    }
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun ask(from: InetAddress, to: InetSocketAddress, question: ByteArray, answer: suspend (DatagramPacket) -> Unit) {
        val socket = runCatching { DatagramSocket(InetSocketAddress(from, 0)) }.getOrNull() ?: return
        socket.use {
            it.soTimeout = 500
            var askedAt = 0L
            while (true) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (System.nanoTime() - askedAt > 4_000_000_000 || askedAt == 0L) {
                    askedAt = System.nanoTime()
                    // A network without multicast: the others may have some
                    if (runCatching { it.send(DatagramPacket(question, question.size, to)) }.isFailure) return
                }
                val packet = DatagramPacket(ByteArray(9_000), 9_000)
                try {
                    runInterruptible { it.receive(packet) }
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: java.io.IOException) {
                    return
                }
                answer(packet)
            }
        }
    }

    private fun addresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .flatMap { it.inetAddresses.toList() }.filter { it is Inet4Address && it.isSiteLocalAddress }
    }.getOrDefault(emptyList())

    // ---------- Chromecast: multicast DNS ----------

    private fun question(): ByteArray = ByteArrayOutputStream().apply {
        write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        CAST.split('.').forEach { write(it.length); write(it.toByteArray()) }
        write(0)
        // PTR, and to answer here rather than to everyone
        write(byteArrayOf(0, 12, 0x80.toByte(), 1))
    }.toByteArray()

    /** The device in an answer, or null when it's about something else. */
    internal fun chromecast(packet: ByteArray, from: InetAddress): CastDevice.Chromecast? = runCatching {
        var at = 12
        fun u8(i: Int) = packet[i].toInt() and 0xff
        fun u16(i: Int) = u8(i) shl 8 or u8(i + 1)
        /** The name at [start], and where what follows it is. Names point back to ones before them. */
        fun name(start: Int): Pair<String, Int> {
            val parts = mutableListOf<String>()
            var i = start
            var next = -1
            var jumps = 0
            while (true) {
                val length = u8(i)
                if (length == 0) { if (next < 0) next = i + 1; break }
                if (length and 0xc0 == 0xc0) {
                    if (next < 0) next = i + 2
                    check(++jumps < 20)
                    i = (length and 0x3f shl 8) or u8(i + 1)
                } else {
                    parts += String(packet, i + 1, length)
                    i += 1 + length
                }
            }
            return parts.joinToString(".") to next
        }
        repeat(u16(4)) { at = name(at).second + 4 }
        var port: Int? = null
        var friendly: String? = null
        repeat(u16(6) + u16(8) + u16(10)) {
            val (owner, after) = name(at)
            val type = u16(after)
            val data = after + 10
            val length = u16(after + 8)
            if (owner.endsWith(CAST, ignoreCase = true)) when (type) {
                33 -> port = u16(data + 4)
                16 -> {
                    var i = data
                    while (i < data + length) {
                        val entry = String(packet, i + 1, u8(i))
                        if (entry.startsWith("fn=")) friendly = entry.substring(3)
                        i += 1 + u8(i)
                    }
                }
            }
            at = data + length
        }
        CastDevice.Chromecast(friendly?.takeIf { it.isNotBlank() } ?: "Chromecast", from, port ?: return null)
    }.getOrNull()

    // ---------- Smart TVs: SSDP and the description each one has ----------

    internal fun location(answer: String): String? =
        answer.lineSequence().firstOrNull { it.startsWith("location:", ignoreCase = true) }?.substringAfter(':')?.trim()

    internal fun dlna(description: String, at: String, address: InetAddress): CastDevice.Dlna? {
        val base = (tag(description, "URLBase") ?: at).toHttpUrlOrNull()?.takeIf { it.host == address.hostAddress } ?: at.toHttpUrlOrNull() ?: return null
        val services = Regex("<service>([\\s\\S]*?)</service>").findAll(description).map { it.groupValues[1] }.toList()
        fun control(type: String) = services.firstOrNull { ":$type:" in tag(it, "serviceType").orEmpty() }?.let { tag(it, "controlURL") }
            // On the device itself, wherever its description says it is
            ?.let(base::resolve)?.takeIf { it.host == base.host }?.toString()
        return CastDevice.Dlna(tag(description, "friendlyName") ?: "TV", address, control("AVTransport") ?: return null, control("RenderingControl"))
    }

    /** The text of the first [name] element. */
    internal fun tag(xml: String, name: String): String? =
        Regex("<(?:\\w+:)?$name(?:\\s[^>]*)?>([^<]*)</(?:\\w+:)?$name>").find(xml)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&apos;", "'")?.replace("&amp;", "&")
}
