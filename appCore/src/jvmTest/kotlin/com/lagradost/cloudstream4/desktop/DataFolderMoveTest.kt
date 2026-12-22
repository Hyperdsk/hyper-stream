package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.download.DownloadManager
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The data folder moved from CloudStream to HyperStream: updating keeps what was in the old one. Temp folders only. */
class DataFolderMoveTest {
    @Test
    fun downloadsGoToAHyperStreamFolder() {
        assertEquals("HyperStream", Platform.defaultDownloadFolder().name)
    }

    @Test
    fun downloadsFollowTheMovedFolder() {
        val base = Files.createTempDirectory("cs-downloads-move").toFile()
        val old = File(base, "Movies/CloudStream/Show/S01E01.mp4").apply { parentFile.mkdirs(); writeText("x") }
        val downloads = Platform.dataFolderIn(base, "Movies/HyperStream", "Movies/CloudStream")
        val new = File(base, "Movies/HyperStream/Show/S01E01.mp4")
        assertEquals("x", new.readText(), "the file came along")
        assertEquals(new.path, DownloadManager.inMovedFolder(old.path, downloads))
        // Already right, or deleted by the user: left as it is
        assertEquals(new.path, DownloadManager.inMovedFolder(new.path, downloads))
        val gone = File(base, "Movies/CloudStream/Show/S01E02.mp4").path
        assertEquals(gone, DownloadManager.inMovedFolder(gone, downloads))
        base.deleteRecursively()
    }

    /** Windows and Linux: from Movies to a Videos folder, which may not be there yet. */
    @Test
    fun downloadsMoveIntoAFolderThatIsNotThereYet() {
        val base = Files.createTempDirectory("cs-downloads-videos").toFile()
        val old = File(base, "Movies/CloudStream/Film.mp4").apply { parentFile.mkdirs(); writeText("x") }
        val downloads = Platform.dataFolderIn(base, "Videos/HyperStream", "Movies/CloudStream")
        assertEquals(File(base, "Videos/HyperStream"), downloads)
        assertEquals("x", File(downloads, "Film.mp4").readText())
        assertFalse(old.exists())
        base.deleteRecursively()
    }

    @Test
    fun oldDownloadsFolderOnlyMovesAtStart() {
        com.lagradost.cloudstream4.desktop.data.AppDirs.root // stays the tests' own folder
        val home = Files.createTempDirectory("cs-downloads-home").toFile()
        val video = File(home, "Movies/CloudStream/Film.mp4").apply { parentFile.mkdirs(); writeText("x") }
        val before = listOf("user.home", "cloudstream.dataDir").associateWith { System.getProperty(it) }
        System.setProperty("user.home", home.path)
        System.clearProperty("cloudstream.dataDir")
        try {
            // Choosing the default folder in Settings while the app runs: the list's paths must stay right
            assertEquals(video.parentFile, Platform.defaultDownloadFolder())
            assertTrue(video.exists())
            val moved = Platform.defaultDownloadFolder(moveOld = true)
            assertEquals("HyperStream", moved.name)
            assertTrue(File(moved, "Film.mp4").exists())
            assertEquals(moved, Platform.defaultDownloadFolder())
        } finally {
            before.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
            home.deleteRecursively()
        }
    }

    @Test
    fun oldFolderMovesOverOnce() {
        val base = Files.createTempDirectory("cs-folder-move").toFile()
        File(base, "CloudStream/data").mkdirs()
        File(base, "CloudStream/data/history.json").writeText("[1]")

        val folder = Platform.dataFolderIn(base, "HyperStream", "CloudStream")
        assertEquals(File(base, "HyperStream"), folder)
        assertEquals("[1]", File(folder, "data/history.json").readText(), "history came along")
        assertFalse(File(base, "CloudStream").exists(), "the old folder is gone, not copied")

        // A new old folder later (an old version run again) is left alone: the new one wins
        File(base, "CloudStream").mkdirs()
        assertEquals(File(base, "HyperStream"), Platform.dataFolderIn(base, "HyperStream", "CloudStream"))
        assertTrue(File(base, "CloudStream").exists())

        // A fresh install: the new name, nothing to move
        val fresh = Files.createTempDirectory("cs-folder-fresh").toFile()
        assertEquals(File(fresh, "HyperStream"), Platform.dataFolderIn(fresh, "HyperStream", "CloudStream"))
        base.deleteRecursively(); fresh.deleteRecursively()
    }
}
