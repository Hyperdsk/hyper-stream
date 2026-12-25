package com.lagradost.cloudstream4.desktop.player

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.DELETE_ON_CLOSE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.SPARSE
import java.nio.file.StandardOpenOption.WRITE

/**
 * What the open videos have streamed so far, on disk, so going back plays it from here instead of
 * downloading it again.
 *
 * One temporary file of fixed-size blocks, shared by every address the player reads: a film is
 * thousands of blocks, an HLS segment a few. Once [maxBytes] are in use, the blocks used longest
 * ago make room. The system removes the file when it's closed, also when the app crashes.
 */
internal class SeekCache private constructor(private val file: FileChannel, maxBytes: Long) : Closeable {
    private data class Id(val key: String, val index: Long)

    /** A block of the file, holding the bytes [from] until [to] of its part of the video. */
    private class Block(val slot: Int) {
        var from = 0
        var to = 0
    }

    private val capacity = (maxBytes / BLOCK).toInt()
    /** Access-ordered: the block used longest ago comes first. */
    private val blocks = LinkedHashMap<Id, Block>(256, 0.75f, true)
    private val free = ArrayDeque<Int>()
    private var used = 0
    private var closed = false

    /** Keeps [count] bytes of [key] that belong at [position]. */
    @Synchronized
    fun write(key: String, position: Long, bytes: ByteArray, offset: Int, count: Int) {
        var done = 0
        while (done < count && !closed) {
            val at = position + done
            val start = (at % BLOCK).toInt()
            val n = minOf(count - done, BLOCK - start)
            val id = Id(key, at / BLOCK)
            val block = blocks[id] ?: Block(slot()).also { blocks[id] = it }
            try {
                val buffer = ByteBuffer.wrap(bytes, offset + done, n)
                val place = block.slot.toLong() * BLOCK + start
                while (buffer.hasRemaining()) file.write(buffer, place + n - buffer.remaining())
            } catch (e: IOException) {
                // The disk is full, say: play on without it
                StreamLog.log("seek cache off: $e")
                close()
                return
            }
            // One stretch per block: joined when they touch, else the new one counts
            if (start <= block.to && start + n >= block.from) {
                block.from = minOf(block.from, start)
                block.to = maxOf(block.to, start + n)
            } else {
                block.from = start
                block.to = start + n
            }
            done += n
        }
    }

    private fun slot(): Int = free.removeFirstOrNull() ?: if (used < capacity) used++ else blocks.entries.iterator().run {
        val slot = next().value.slot
        remove()
        slot
    }

    /** Reads what's kept of [key] from [position] on into [into], at most [max] bytes. 0 when there's nothing. */
    @Synchronized
    fun read(key: String, position: Long, into: ByteArray, offset: Int = 0, max: Int = into.size): Int {
        val start = (position % BLOCK).toInt()
        val block = blocks[Id(key, position / BLOCK)] ?: return 0
        if (closed || start < block.from || start >= block.to) return 0
        val n = minOf(max, block.to - start)
        val buffer = ByteBuffer.wrap(into, offset, n)
        return try {
            while (buffer.hasRemaining()) {
                if (file.read(buffer, block.slot.toLong() * BLOCK + start + n - buffer.remaining()) < 0) return 0
            }
            n
        } catch (e: IOException) {
            StreamLog.log("seek cache off: $e")
            close()
            0
        }
    }

    /** All of [start] until [end] of [key], or null when any of it is missing. */
    fun readFully(key: String, start: Long, end: Long): ByteArray? {
        if (!holds(key, start, end)) return null
        val bytes = ByteArray((end - start).toInt())
        var done = 0
        while (done < bytes.size) {
            val n = read(key, start + done, bytes, done, bytes.size - done)
            if (n == 0) return null
            done += n
        }
        return bytes
    }

    /** Whether all of [start] until [end] of [key] is here. */
    fun holds(key: String, start: Long, end: Long): Boolean = kept(key, start, end) >= end

    /** The end of the unbroken stretch from [start], looking no further than [end]. */
    @Synchronized
    private fun kept(key: String, start: Long, end: Long): Long {
        var at = start
        while (at < end) {
            val block = blocks[Id(key, at / BLOCK)] ?: break
            val offset = (at % BLOCK).toInt()
            if (offset < block.from || offset >= block.to) break
            at += block.to - offset
            if (block.to < BLOCK) break
        }
        return minOf(at, end)
    }

    /**
     * Where a download from [start] can stop because the rest is here: the first stretch before
     * [end] of at least [WORTHWHILE] bytes, or up to the end itself. Shorter ones are downloaded
     * over: each break is a new request, which costs more than they save.
     */
    @Synchronized
    fun nextStretch(key: String, start: Long, end: Long): Long {
        var index = start / BLOCK + 1
        while (index * BLOCK < end) {
            val from = index * BLOCK
            val until = kept(key, from, end)
            if (until >= end || until - from >= WORTHWHILE) return from
            index = maxOf(index + 1, until / BLOCK + 1)
        }
        return end
    }

    /** Frees everything whose key [matches]. */
    @Synchronized
    fun forget(matches: (String) -> Boolean) {
        val all = blocks.entries.iterator()
        while (all.hasNext()) {
            val (id, block) = all.next()
            if (matches(id.key)) {
                free += block.slot
                all.remove()
            }
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        blocks.clear()
        runCatching { file.close() }
    }

    companion object {
        const val BLOCK = 256 * 1024
        /** A kept stretch this long is worth ending a download for. */
        const val WORTHWHILE = 16L shl 20
        /** About an hour of a 1080p film. */
        private const val MAX_BYTES = 2L shl 30
        /** Less than this isn't worth having. */
        private const val MIN_BYTES = 64L shl 20

        /** An empty cache, using at most a tenth of the free disk space. Null when the disk is nearly full. */
        fun create(maxBytes: Long = MAX_BYTES): SeekCache? = runCatching {
            val path = Files.createTempDirectory("hyperstream").resolve("seek")
            // On Mac and Linux the name goes at once, so the folder can too
            val room = minOf(maxBytes, Files.getFileStore(path.parent).usableSpace / 10)
            if (room < minOf(MIN_BYTES, maxBytes)) {
                Files.delete(path.parent)
                return null
            }
            val file = FileChannel.open(path, CREATE_NEW, READ, WRITE, SPARSE, DELETE_ON_CLOSE)
            if (!runCatching { Files.delete(path.parent) }.isSuccess) path.parent.toFile().deleteOnExit()
            SeekCache(file, room)
        }.onFailure { StreamLog.log("no seek cache: $it") }.getOrNull()
    }
}
