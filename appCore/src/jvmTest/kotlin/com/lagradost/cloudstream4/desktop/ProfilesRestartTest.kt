package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.data.AppDirs
import kotlin.test.AfterTest
import java.io.File
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.Profile
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.ProfilesState
import com.lagradost.cloudstream4.desktop.data.jsonFile
import org.junit.Assume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The app starting with profiles saved by an earlier run. Alone in its class: they're read once a run. */
class ProfilesRestartTest {
    /** Even when skipped, what it wrote would be there for a test with a profile of the same id. */
    @AfterTest
    fun leavesNothing() {
        Profiles.clearAll()
        File(AppDirs.data, "profiles/samsamsamsam").deleteRecursively()
    }

    @Test
    fun startsInTheProfileLeftOpen() {
        // Run with other classes, they may have been read already
        Assume.assumeTrue(System.getProperty("cloudstream.dataDir") != null)
        val sam = "samsamsamsam"
        jsonFile<ProfilesState>("profiles.json") { ProfilesState() }.write(ProfilesState(listOf(Profile("main", "Me"), Profile(sam, "Sam"), Profile("../bad", "Bad")), activeId = sam))
        jsonFile<List<HistoryEntry>>("profiles/$sam/history.json") { emptyList() }.write(listOf(HistoryEntry("u", "A", "Theirs", null, null, "d", null, null, null, 1, 2)))
        Assume.assumeTrue(Profiles.state.value.profiles.size > 1)
        assertEquals(listOf("main", sam), Profiles.state.value.profiles.map { it.id })
        assertTrue(Profiles.choosing.value, "asks who's watching")
        assertEquals(listOf("Theirs"), LibraryStore.state.value.history.map { it.name })
        assertTrue(LibraryStore.main.state.value.history.isEmpty())
    }
}
