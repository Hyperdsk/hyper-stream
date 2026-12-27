package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.player.SkipStamp
import com.lagradost.cloudstream4.desktop.player.SkipStamps
import com.lagradost.cloudstream4.desktop.player.SkipType
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SavedSkipTimesTest {
    @Test
    fun savedTimesServeOfflineWithTheRealLength() {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-skips").toString())
        // As saved when a download finished: the video's length unknown, credits open-ended
        SkipStamps.save("Api", "ep1", SkipStamps.Saved("TheIntroDB", listOf(
            SkipStamp(SkipType.Intro, 30_000, 90_000),
            SkipStamp(SkipType.Credits, 1_400_000, SkipStamps.TO_THE_END),
        )))
        val offline = SkipStamps.saved("Api", "ep1", durationMs = 1_500_000, hasNextEpisode = true)
        assertEquals(listOf(90_000L, 1_500_000L), offline.map { it.stamp.endMs })
        assertEquals(listOf(false, true), offline.map { it.skipToNextEpisode }, "credits to the end lead to the next episode")
        assertTrue(SkipStamps.saved("Api", "other", 1_500_000, true).isEmpty())
    }
}
