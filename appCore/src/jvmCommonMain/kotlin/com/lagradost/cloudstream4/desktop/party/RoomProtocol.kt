package com.lagradost.cloudstream4.desktop.party

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * A room's code: which server it's on, then eight random characters. Whoever has it can join, and
 * the key its messages are encrypted with comes from it, so it's never sent anywhere.
 */
object RoomCode {
    // Without the pairs that look alike: 0 and O, 1 and I
    private const val LETTERS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val LENGTH = 9

    /** Rooms on the Supabase project. Another server gets a letter of its own, so older apps can tell. */
    const val SUPABASE = 'A'

    fun create(): String = SUPABASE + SecureRandom().let { r -> String(CharArray(LENGTH - 1) { LETTERS[r.nextInt(LETTERS.length)] }) }

    /** "AK7QM4XPD" as people read it out: A-K7QM-4XPD. */
    fun show(code: String): String = if (code.length != LENGTH) code else "${code[0]}-${code.substring(1, 5)}-${code.substring(5)}"

    /** What was typed, with or without its dashes, or null when it can't be a code. */
    fun read(text: String): String? =
        text.uppercase().filter { it.isLetterOrDigit() }.takeIf { it.length == LENGTH && it.all { c -> c in LETTERS } }

    fun isKnownServer(code: String): Boolean = code.firstOrNull() == SUPABASE
}

/** Encrypts a room's messages. Slow to make on purpose, so guessing codes from what a server sees isn't practical. */
class RoomCipher(code: String) {
    private val key: SecretKeySpec
    /** The room's name on the server, which says nothing about its code. */
    val topic: String

    init {
        val made = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(code.toCharArray(), "hyper-stream-room-1".toByteArray(), 150_000, 512)).encoded
        key = SecretKeySpec(made, 0, 32, "AES")
        topic = made.copyOfRange(32, 48).joinToString("") { "%02x".format(it) }
    }

    fun seal(text: String): String {
        val iv = ByteArray(IV).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        return Base64.getEncoder().encodeToString(iv + cipher.doFinal(text.toByteArray()))
    }

    /** Null for anything that wasn't sealed with this room's code, or is longer than a message can be. */
    fun open(sealed: String): String? {
        if (sealed.length > MAX_SEALED) return null
        return runCatching {
            val bytes = Base64.getDecoder().decode(sealed)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV)) }
            String(cipher.doFinal(bytes, IV, bytes.size - IV))
        }.getOrNull()
    }

    private companion object {
        const val IV = 12
        const val MAX_SEALED = 16_000
        val random = SecureRandom()
    }
}

/** What a room watches, as far as another device needs it to find the same. Never a video's link. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class RoomTitle(
    @JsonProperty("name") val name: String,
    @JsonProperty("year") val year: Int? = null,
    @JsonProperty("imdb") val imdb: String? = null,
    @JsonProperty("tmdb") val tmdb: String? = null,
    @JsonProperty("apiName") val apiName: String = "",
    /** Its page on that extension's own site, or the extension's own id for it ([isPageId]). Left out when it's anything else. */
    @JsonProperty("url") val url: String? = null,
    @JsonProperty("live") val live: Boolean = false,
    /** The extension [apiName] comes with, for someone who doesn't have it. */
    @JsonProperty("extension") val extension: RoomExtension? = null,
) {
    companion object {
        private val PAGE_ID = Regex("""\{"\w+":"?[\w -]*"?(,"\w+":"?[\w -]*"?)*\}""")

        /** {"id":"1271729195"}, as some extensions have in place of an address. Without a dot, slash or @ it can't lead to another site. */
        fun isPageId(url: String): Boolean = url.length <= 200 && PAGE_ID.matches(url)
    }
}

/** An extension and the repository it's from. Installing one runs its code, so that's only ever done when the person here says so. */
data class RoomExtension(
    @JsonProperty("internalName") val internalName: String,
    @JsonProperty("repositoryUrl") val repositoryUrl: String,
) {
    /** Null when it can't be offered: only https, and nothing in the address that could be someone's own key or password. */
    fun checked(): RoomExtension? {
        val url = repositoryUrl.takeIf { it.length <= 500 }?.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null) return null
        // As it's shown: a name can't be made to look like another
        return takeIf { internalName.isNotEmpty() && Packet.plain(internalName, 128) == internalName }
    }
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class RoomMedia(
    @JsonProperty("title") val title: RoomTitle,
    @JsonProperty("season") val season: Int? = null,
    @JsonProperty("episode") val episode: Int? = null,
    @JsonProperty("episodeName") val episodeName: String? = null,
) {
    /** "S2:E4", "Episode 4", or null for a film. */
    fun episodeLabel(): String? = when {
        episode != null && season != null -> "S$season:E$episode"
        episode != null -> "Episode $episode"
        else -> episodeName
    }

    /** "The Long Show S2:E4" */
    @get:JsonIgnore
    val shortName: String get() = listOfNotNull(title.name, episodeLabel()).joinToString(" ")

    fun isSameEpisode(other: RoomMedia): Boolean =
        episode == other.episode && (season ?: 1) == (other.season ?: 1) && (episode != null || episodeName == other.episodeName)
}

/** Everything about what plays, from the device that keeps time for the room. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class RoomPlayback(
    /** Goes up each time another device takes over keeping time; [rev] with each change after that. */
    @JsonProperty("term") val term: Int = 1,
    @JsonProperty("rev") val rev: Long = 0,
    /** Who started the room, and may keep the controls to themselves. */
    @JsonProperty("owner") val owner: String = "",
    @JsonProperty("hostOnly") val hostOnly: Boolean = false,
    /** Everyone, longest here first: who takes over next. */
    @JsonProperty("order") val order: List<String> = emptyList(),
    @JsonProperty("media") val media: RoomMedia? = null,
    /** Goes up with each video chosen, and [seekId] with each jump. */
    @JsonProperty("mediaId") val mediaId: Int = 0,
    @JsonProperty("seekId") val seekId: Int = 0,
    @JsonProperty("playing") val playing: Boolean = false,
    /** Whose video is still loading. The others stand still meanwhile. */
    @JsonProperty("waiting") val waiting: List<String> = emptyList(),
    /** Where it was at [atMs] on the sender's clock. */
    @JsonProperty("positionMs") val positionMs: Long = 0,
    @JsonProperty("atMs") val atMs: Long = 0,
    @JsonProperty("rate") val rate: Float = 1f,
    @JsonProperty("lengthMs") val lengthMs: Long = 0,
    /** What plays after this, in order. */
    @JsonProperty("queue") val queue: List<QueuedMedia> = emptyList(),
    /** The sender knows of [queue]. Versions up to 2.3.3 don't: they leave both out. */
    @JsonProperty("hasQueue") val hasQueue: Boolean = false,
    /** Who made the last change, and what it was. */
    @JsonProperty("by") val by: String? = null,
    @JsonProperty("action") val action: String? = null,
) {
    /** The video moves right now. */
    val running: Boolean get() = playing && waiting.isEmpty()
}

data class QueuedMedia(
    @JsonProperty("id") val id: Long,
    /** Who added it. */
    @JsonProperty("by") val by: String,
    @JsonProperty("media") val media: RoomMedia,
)

/** Something someone wants to happen for everyone. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class RoomAsk(
    @JsonProperty("action") val action: String,
    @JsonProperty("positionMs") val positionMs: Long? = null,
    @JsonProperty("rate") val rate: Float? = null,
    @JsonProperty("media") val media: RoomMedia? = null,
    @JsonProperty("on") val on: Boolean? = null,
    /** Which one of the queue. */
    @JsonProperty("queued") val queued: Long? = null,
    /** Its new place in the queue, from 0. */
    @JsonProperty("place") val place: Int? = null,
) {
    companion object {
        const val PLAY = "play"
        const val PAUSE = "pause"
        const val SEEK = "seek"
        const val RATE = "rate"
        const val MEDIA = "media"
        const val HOST_ONLY = "hostOnly"
        const val QUEUE = "queue"
        const val UNQUEUE = "unqueue"
        const val PLAY_QUEUED = "playQueued"
        const val MOVE_QUEUED = "moveQueued"
        /** What a leader without a queue ([RoomPlayback.hasQueue]) can't do. */
        val OF_QUEUE = setOf(QUEUE, UNQUEUE, PLAY_QUEUED, MOVE_QUEUED)
        val ALL = setOf(PLAY, PAUSE, SEEK, RATE, MEDIA, HOST_ONLY) + OF_QUEUE
    }
}

/** How someone's own video is doing. */
enum class Phase {
    /** Not looking at the video. */
    Away,
    /** Loading: the room waits. */
    Loading,
    /** Late, and catching up without anyone waiting. */
    Catching,
    Ready,
    /** Paused by their device, a phone call for one. The room goes on. */
    Held,
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class RoomStatus(
    @JsonProperty("mediaId") val mediaId: Int,
    @JsonProperty("phase") val phase: Phase,
    @JsonProperty("lengthMs") val lengthMs: Long = 0,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class Packet(
    @JsonProperty("kind") val kind: String,
    @JsonProperty("from") val from: String = "",
    /** For one person only, though everyone receives it. */
    @JsonProperty("to") val to: String? = null,
    @JsonProperty("playback") val playback: RoomPlayback? = null,
    @JsonProperty("ask") val ask: RoomAsk? = null,
    @JsonProperty("status") val status: RoomStatus? = null,
    @JsonProperty("text") val text: String? = null,
    @JsonProperty("t0") val t0: Long? = null,
    @JsonProperty("t1") val t1: Long? = null,
) {
    fun write(): String = jsonMapper.writeValueAsString(this)

    companion object {
        const val HELLO = "hello"
        const val PLAYBACK = "playback"
        const val ASK = "ask"
        const val STATUS = "status"
        const val LEAD = "lead"
        const val PING = "ping"
        const val PONG = "pong"
        const val CHAT = "chat"
        const val REACT = "react"

        val REACTIONS = listOf("😂", "❤️", "😮", "😢", "👏", "🔥")
        const val MAX_CHAT = 300
        const val MAX_NAME = 24
        const val MAX_PEOPLE = 10
        const val MAX_QUEUE = 20
        /** What a message can hold once it's sealed ([RoomCipher] refuses longer ones), in bytes. */
        const val MAX_BYTES = 11_500

        private const val DAY = 24 * 60 * 60 * 1000L
        private val ID = Regex("[0-9a-f]{16}")

        /** Reads what another device sent. Anyone with the code can send anything, so whatever isn't sensible is dropped. */
        fun read(text: String): Packet? = runCatching { jsonMapper.readValue<Packet>(text) }.getOrNull()?.checked()

        fun isId(id: String) = ID.matches(id)

        /** One line of plain text: no line breaks, invisible or direction-changing characters. */
        fun plain(text: String?, max: Int): String {
            val kept = StringBuilder()
            text.orEmpty().take(max * 4).codePoints().forEach { c ->
                when (Character.getType(c).toByte()) {
                    Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> kept.append(' ')
                    // The joiner inside family and flag emoji is one of these too, and harmless
                    Character.FORMAT -> if (c == 0x200D) kept.appendCodePoint(c)
                    Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> Unit
                    else -> kept.appendCodePoint(c)
                }
            }
            val line = kept.toString().replace(Regex("\\s+"), " ").trim()
            // Not through the middle of an emoji
            return if (line.length <= max) line else line.take(if (line[max - 1].isHighSurrogate()) max - 1 else max)
        }

        private fun Packet.checked(): Packet? {
            if (!isId(from) || (to != null && !isId(to))) return null
            return copy(
                playback = playback?.let { it.checked() ?: return null },
                ask = ask?.let { it.checked() ?: return null },
                status = status?.let { it.copy(lengthMs = it.lengthMs.coerceIn(0, DAY)) },
                text = when (kind) {
                    CHAT -> plain(text, MAX_CHAT).ifEmpty { return null }
                    REACT -> text?.takeIf { it in REACTIONS } ?: return null
                    else -> null
                },
            )
        }

        private fun RoomPlayback.checked(): RoomPlayback? {
            if (!isId(owner) || !rate.isFinite() || (by != null && !isId(by))) return null
            return copy(
                term = term.coerceIn(1, Int.MAX_VALUE - 1),
                order = order.filter(::isId).distinct().take(MAX_PEOPLE * 2),
                waiting = waiting.filter(::isId).distinct().take(MAX_PEOPLE * 2),
                positionMs = positionMs.coerceIn(0, DAY),
                lengthMs = lengthMs.coerceIn(0, DAY),
                rate = rate.coerceIn(0.25f, 3f),
                media = media?.let { it.checked() ?: return null },
                action = action?.takeIf { it in RoomAsk.ALL },
                queue = queue.take(MAX_QUEUE).filter { isId(it.by) }.distinctBy { it.id }.mapNotNull { q -> q.media.checked()?.let { q.copy(media = it) } },
            )
        }

        private fun RoomAsk.checked(): RoomAsk? {
            if (action !in RoomAsk.ALL || rate?.isFinite() == false) return null
            return copy(positionMs = positionMs?.coerceIn(0, DAY), rate = rate?.coerceIn(0.25f, 3f), media = media?.let { it.checked() ?: return null })
        }

        private fun RoomMedia.checked(): RoomMedia? = copy(
            title = title.copy(
                name = plain(title.name, 200).ifEmpty { return null },
                year = title.year?.takeIf { it in 1870..2200 },
                imdb = title.imdb?.takeIf { Regex("tt\\d{5,12}").matches(it) },
                tmdb = title.tmdb?.takeIf { Regex("\\d{1,12}").matches(it) },
                apiName = plain(title.apiName, 80),
                extension = title.extension?.checked(),
                url = title.url?.takeIf { RoomTitle.isPageId(it) || it.length <= 2_000 && (it.startsWith("https://") || it.startsWith("http://")) },
            ),
            season = season?.takeIf { it in 0..10_000 },
            episode = episode?.takeIf { it in 0..100_000 },
            episodeName = plain(episodeName, 120).ifEmpty { null },
        )
    }
}

/**
 * A room on a server that passes messages between the people in it. The only thing that knows which
 * server that is: rooms, chat and the screens work the same over any other. What it carries is
 * encrypted already. Its answers can come on any thread.
 */
interface RoomConnection {
    /** Joins and stays joined, connecting again by itself, until [leave]. [about]: shown to the others while here. */
    fun join(topic: String, me: String, about: String, listener: Listener)

    /** Sends to everyone else. False when not connected: it isn't sent later. */
    fun send(text: String): Boolean
    fun leave()

    interface Listener {
        fun connected()
        fun lost()
        /** It can't be joined at all, and nothing more comes. */
        fun failed(message: String)
        fun received(text: String)
        /** Everyone here now, this device too, with what they said about themselves. */
        fun here(people: Map<String, String>)
    }
}
