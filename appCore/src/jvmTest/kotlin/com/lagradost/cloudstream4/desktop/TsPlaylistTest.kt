package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.download.TsPlaylist
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TsPlaylistTest {
    private fun pat() = ByteArray(188).apply { this[0] = 0x47; this[1] = 0x40; this[3] = 0x10 }

    /** A video PES start on pid 256 at [seconds], flagged as a keyframe when [key]. */
    private fun video(seconds: Double, key: Boolean) = ByteArray(188).apply {
        val pts = (seconds * 90_000).toLong()
        this[0] = 0x47; this[1] = 0x41; this[2] = 0x00; this[3] = 0x30
        this[4] = 1; this[5] = if (key) 0x40 else 0
        val s = 6
        this[s + 2] = 1; this[s + 3] = 0xE0.toByte(); this[s + 7] = 0x80.toByte(); this[s + 8] = 5
        this[s + 9] = (0x21 or ((pts shr 29).toInt() and 0x0E)).toByte()
        this[s + 10] = (pts shr 22).toByte()
        this[s + 11] = ((pts shr 14).toInt() or 1).toByte()
        this[s + 12] = (pts shr 7).toByte()
        this[s + 13] = ((pts shl 1).toInt() or 1).toByte()
    }

    @Test
    fun splitsAtEachSegmentsPat() {
        val file = File.createTempFile("tsplaylist", ".ts").apply { deleteOnExit() }
        // Three segments of 4 s: PAT, keyframe, other frames
        file.writeBytes(
            (0 until 3).flatMap { seg ->
                listOf(pat(), video(10.0 + seg * 4, true), video(10.0 + seg * 4 + 2, false))
            }.reduce(ByteArray::plus)
        )
        val segments = TsPlaylist.index(file)!!
        assertEquals(listOf(0L, 564L, 1128L), segments.map { it.offset })
        assertEquals(listOf(564L, 564L, 564L), segments.map { it.length })
        assertEquals(4.0, segments[0].duration, 0.001)
        assertEquals(2.04, segments[2].duration, 0.001)
    }

    @Test
    fun noKeyframesMeansNoPlaylist() {
        val file = File.createTempFile("tsplaylist", ".ts").apply { deleteOnExit() }
        file.writeBytes(pat() + video(1.0, false) + video(2.0, false))
        assertNull(TsPlaylist.index(file))
    }
}
