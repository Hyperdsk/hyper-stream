package com.lagradost.cloudstream4.desktop

import java.io.File
import java.nio.file.Files

/** A 20 second video with two sound and two subtitle tracks; a red square moves right by 30 pixels a second. */
internal object TestClip {
    /** A copy in a folder of its own, for the player to open. */
    fun copy(): File = Files.createTempDirectory("clip").resolve("tracks.mkv").toFile().apply {
        writeBytes(checkNotNull(TestClip::class.java.getResourceAsStream("/player/tracks.mkv")).readBytes())
    }
}
