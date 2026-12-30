package com.lagradost.cloudstream4.desktop.download

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.ceil

/**
 * A downloaded HLS stream whose audio is in its own playlist, as many sites serve them. The tracks
 * become one .mkv once they are here (see [MkvWriter]). Until then, and for good when their format
 * can't be put in one, they are apart: each track's segments are joined into
 * one file, and local playlists address every segment by byte range. Both mpv and ExoPlayer
 * play the folder's master.m3u8 offline, with seeking.
 *
 * Folder layout: `video.ts`, `audio-0.ts` and on (or .aac, .mp4), an optional `.init` file for fragmented
 * MP4 streams, an `.idx` file per track listing each segment's duration and size (so an
 * interrupted download resumes), and the playlists.
 */
internal class HlsTrack(private val dir: File, val name: String) {
    data class Segment(val duration: Double, val length: Long)

    private val index = File(dir, "$name.idx")
    private val initFile = File(dir, "$name.init")
    val segments = mutableListOf<Segment>()
    private var data: File? = null

    val bytes: Long get() = segments.sumOf { it.length }
    val duration: Double get() = segments.sumOf { it.duration }

    val file: File get() = checkNotNull(data) { "No $name data was downloaded." }
    val init: File? get() = initFile.takeIf { it.length() > 0 }

    /**
     * Picks up a previous run: keeps the segments its index lists and cuts off anything written
     * after. More segments than the stream has ([expected]) are from another one, and start again.
     */
    fun load(expected: Int = Int.MAX_VALUE) {
        read()
        val file = data
        if (segments.size > expected) {
            file?.delete()
            data = null
        }
        if (data == null || file == null) {
            segments.clear()
            index.delete()
        } else {
            RandomAccessFile(file, "rw").use { it.setLength(bytes) }
        }
    }

    /** What's here so far, changing nothing: the track may still be downloading. */
    fun read() {
        segments.clear()
        data = dir.listFiles()?.firstOrNull {
            it.name.startsWith("$name.") && it.extension !in setOf("idx", "m3u8", "init")
        }
        if (index.exists()) {
            index.readLines().mapNotNullTo(segments) { line ->
                val (d, l) = line.split(' ').takeIf { it.size == 2 } ?: return@mapNotNullTo null
                Segment(d.toDoubleOrNull() ?: return@mapNotNullTo null, l.toLongOrNull() ?: return@mapNotNullTo null)
            }
        }
    }

    /** Saves the fMP4 initialization segment, without which its media segments can't be decoded. */
    fun saveInit(chunk: ByteArray) {
        if (chunk.isNotEmpty()) initFile.writeBytes(chunk)
    }

    fun append(chunk: ByteArray, duration: Double) {
        val file = data ?: File(dir, "$name.${extensionOf(chunk)}").also { data = it }
        FileOutputStream(file, true).use { it.write(chunk) }
        // The index is written after the data, so a crash in between only leaves bytes that load() cuts off
        index.appendText("$duration ${chunk.size}\n")
        segments += Segment(duration, chunk.size.toLong())
    }

    /** Writes `name.m3u8`, every segment a byte range of the track file, up to [seconds] in. */
    fun writePlaylist(seconds: Double = Double.MAX_VALUE): String {
        val file = file
        val hasInit = init != null
        val text = buildString {
            appendLine("#EXTM3U")
            // EXT-X-MAP was added in version 5; keep older TS playlists at version 4
            appendLine("#EXT-X-VERSION:${if (hasInit) 6 else 4}")
            appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
            appendLine("#EXT-X-TARGETDURATION:${ceil(segments.maxOfOrNull { it.duration } ?: 10.0).toInt().coerceAtLeast(1)}")
            appendLine("#EXT-X-MEDIA-SEQUENCE:0")
            if (hasInit) appendLine("#EXT-X-MAP:URI=\"${initFile.name}\"")
            var offset = 0L
            var at = 0.0
            for (s in segments) {
                // Half a second over is the same end: tracks aren't cut at the very same places
                if (at + s.duration > seconds + 0.5 && at > 0) break
                at += s.duration
                appendLine("#EXTINF:${s.duration},")
                appendLine("#EXT-X-BYTERANGE:${s.length}@$offset")
                appendLine(file.name)
                offset += s.length
            }
            appendLine("#EXT-X-ENDLIST")
        }
        File(dir, "$name.m3u8").writeText(text)
        return "$name.m3u8"
    }

    private fun extensionOf(chunk: ByteArray): String = when {
        // MPEG-TS packets start with the sync byte 0x47
        chunk.isNotEmpty() && chunk[0] == 0x47.toByte() -> "ts"
        // ADTS AAC frames start with 0xFFF
        chunk.size > 1 && chunk[0] == 0xFF.toByte() && (chunk[1].toInt() and 0xF0) == 0xF0 -> "aac"
        else -> "mp4"
    }
}

internal object HlsPackage {
    const val MASTER = "master.m3u8"

    /** A comment to players: the whole length of an unfinished download, in seconds. */
    private const val LENGTH = "#HYPERSTREAM-LENGTH:"

    /**
     * Makes the part of an unfinished download that has both picture and sound playable. Returns its
     * length and the whole one's, in seconds, or null when there's too little.
     */
    fun prepareUnfinished(dir: File): Pair<Double, Double>? {
        val lines = File(dir, MASTER).takeIf { it.isFile }?.readLines() ?: return null
        val length = lines.firstOrNull { it.startsWith(LENGTH) }?.removePrefix(LENGTH)?.toDoubleOrNull() ?: return null
        val names = lines.filter { it.startsWith("#EXT-X-MEDIA") }.mapNotNull { Regex("URI=\"([^\"]*)\"").find(it)?.groupValues?.get(1) } + lines.last { it.isNotBlank() }
        val tracks = names.map { name -> HlsTrack(dir, name.removeSuffix(".m3u8")).apply { read() } }
        val ready = tracks.minOf { it.duration }
        if (ready < 10 && ready < length - 1) return null
        tracks.forEach { it.writePlaylist(ready) }
        return ready to length
    }

    /** The folder a split-track download is saved in, next to where a single file would go. */
    fun folderFor(base: File) = File(base.path + ".hls")

    fun isPackage(file: File) = file.name == MASTER && file.parentFile?.name?.endsWith(".hls") == true

    /** The tracks of a finished package, the video first, read from its master playlist. */
    fun inputs(dir: File): List<MkvWriter.Input> {
        val lines = File(dir, MASTER).readLines()
        fun input(playlist: String, line: String?): MkvWriter.Input {
            val name = playlist.removeSuffix(".m3u8")
            fun attribute(key: String) = line?.let { Regex("[:,]$key=\"([^\"]*)\"").find(it)?.groupValues?.get(1) }
            val data = dir.listFiles()?.firstOrNull { it.name.startsWith("$name.") && it.extension !in setOf("idx", "m3u8", "init") }
            return MkvWriter.Input(
                checkNotNull(data) { "$name is missing." }, File(dir, "$name.init").takeIf { it.length() > 0 },
                attribute("NAME"), attribute("LANGUAGE"), line != null && "DEFAULT=YES" in line,
            )
        }
        val video = lines.last { it.isNotBlank() && !it.startsWith("#") }
        val audio = lines.filter { it.startsWith("#EXT-X-MEDIA:TYPE=AUDIO") }
        return listOf(input(video, audio.firstOrNull { "URI=" !in it })) +
            audio.mapNotNull { line -> Regex("URI=\"([^\"]*)\"").find(line)?.let { input(it.groupValues[1], line) } }
    }

    /** One language. [track] is null when it's inside the video. */
    class Audio(val track: HlsTrack?, val name: String, val language: String?, val default: Boolean)

    /**
     * Writes the master playlist that pairs the video with its audio. Returns the master file. With
     * a [length] it's for a download that is only starting: that is how many seconds it will have, and the
     * tracks' own playlists come when it's watched (see [prepareUnfinished]).
     */
    fun writeMaster(dir: File, video: HlsTrack, audio: List<Audio>, width: Int?, height: Int?, length: Double? = null): File {
        fun playlist(track: HlsTrack) = if (length == null) track.writePlaylist() else "${track.name}.m3u8"
        val videoPlaylist = playlist(video)
        val seconds = video.duration.coerceAtLeast(1.0)
        val bandwidth = ((video.bytes + audio.sumOf { it.track?.bytes ?: 0 }) * 8 / seconds).toLong().coerceAtLeast(1)
        fun quoted(s: String) = s.replace("\"", "'")
        val text = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:4")
            length?.let { appendLine("$LENGTH$it") }
            for (a in audio) {
                append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"${quoted(a.name)}\"")
                if (!a.language.isNullOrBlank()) append(",LANGUAGE=\"${quoted(a.language)}\"")
                append(",DEFAULT=${if (a.default) "YES" else "NO"},AUTOSELECT=YES")
                appendLine(a.track?.let { ",URI=\"${playlist(it)}\"" }.orEmpty())
            }
            append("#EXT-X-STREAM-INF:BANDWIDTH=$bandwidth")
            if (width != null && height != null && width > 0 && height > 0) append(",RESOLUTION=${width}x$height")
            appendLine(",AUDIO=\"audio\"")
            appendLine(videoPlaylist)
        }
        return File(dir, MASTER).apply { writeText(text) }
    }
}
