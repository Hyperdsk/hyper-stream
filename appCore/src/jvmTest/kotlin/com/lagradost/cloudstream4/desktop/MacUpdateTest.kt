package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.update.MacUpdate
import com.lagradost.cloudstream4.desktop.update.UpdateChecker
import org.junit.Assume.assumeTrue
import org.junit.Before
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Mac app replacing itself, with small stand-in apps and the real script, codesign and ditto. */
class MacUpdateTest {
    private val dir = Files.createTempDirectory("hs mac update").toFile()

    @Before
    fun onAMac() = assumeTrue(Platform.isMac)

    private fun run(vararg command: String) {
        val p = ProcessBuilder(*command).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), out)
    }

    /** An app that writes its version to [dir]/opened when it's opened. */
    private fun app(folder: String, version: String, id: String = "com.lagradost.cloudstream4.desktop"): File {
        val app = File(dir, "$folder/HyperStream.app")
        File(app, "Contents/MacOS").mkdirs()
        File(app, "Contents/Info.plist").writeText(
            """<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict><key>CFBundleIdentifier</key><string>$id</string>
            <key>CFBundleExecutable</key><string>HyperStream</string><key>CFBundlePackageType</key><string>APPL</string>
            <key>LSUIElement</key><true/><key>CFBundleShortVersionString</key><string>$version</string></dict></plist>"""
        )
        File(app, "Contents/MacOS/HyperStream").apply { writeText("#!/bin/sh\necho $version > '$dir/opened'\n"); setExecutable(true) }
        run("/usr/bin/codesign", "--force", "-s", "-", app.path)
        return app
    }

    private fun zip(app: File) = File(dir, "updates/9.0.2/HyperStream-9.0.2-macos-apple-silicon.zip").also {
        it.parentFile.mkdirs()
        run("/usr/bin/ditto", "-c", "-k", "--keepParent", app.path, it.path)
    }

    private fun version(app: File) = Regex("<string>(9[^<]+)").find(File(app, "Contents/Info.plist").readText())!!.groupValues[1]

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) { if (System.currentTimeMillis() > end) error("waited for $what"); Thread.sleep(50) }
    }

    @Test
    fun waitsForTheAppToQuitThenSwapsAndOpensTheNewOne() {
        val old = app("Applications", "9.0.1")
        val new = MacUpdate.unpack(zip(app("built", "9.0.2")), "9.0.2")
        val running = ProcessBuilder("sleep", "2").start()
        val script = MacUpdate.swapAfter(running.pid(), old, new, File(dir, "updates/failed"), reopen = true)
        Thread.sleep(800)
        assertEquals("9.0.1", version(old), "still running, so nothing is touched")
        assertEquals(0, script.waitFor())
        assertFalse(running.isAlive)
        assertEquals("9.0.2", version(old))
        waitFor("the new app to open") { File(dir, "opened").exists() && File(dir, "opened").readText().trim() == "9.0.2" }
        assertEquals(listOf("HyperStream.app"), old.parentFile.list()!!.toList(), "nothing left beside it")
        assertFalse(UpdateChecker.takeFailedInstall(File(dir, "updates")))
    }

    @Test
    fun theOldAppStaysWhenTheNewOneCantTakeItsPlace() {
        val old = app("Applications", "9.0.1")
        val folder = old.parentFile
        File(dir, "updates").mkdirs()
        val new = app("built", "9.0.2")
        folder.setWritable(false)
        try {
            val script = MacUpdate.swapAfter(ProcessBuilder("true").start().also { it.waitFor() }.pid(), old, new, File(dir, "updates/failed"), reopen = true)
            assertEquals(0, script.waitFor())
        } finally {
            folder.setWritable(true)
        }
        assertEquals("9.0.1", version(old))
        waitFor("the old app to open again") { File(dir, "opened").exists() && File(dir, "opened").readText().trim() == "9.0.1" }
        assertTrue(UpdateChecker.takeFailedInstall(File(dir, "updates")), "and it says so")
        assertFalse(UpdateChecker.takeFailedInstall(File(dir, "updates")), "once")

        // The new version went missing before the app quit
        MacUpdate.swapAfter(1_000_000, old, File(dir, "gone.app"), File(dir, "updates/failed"), reopen = false).waitFor()
        assertEquals("9.0.1", version(old))
        assertTrue(UpdateChecker.takeFailedInstall(File(dir, "updates")))
        assertEquals(listOf("HyperStream.app"), folder.list()!!.toList())
    }

    @Test
    fun refusesAnUpdateThatIsntThisAppWhole() {
        assertFailsWith<IOException> { MacUpdate.unpack(zip(app("other", "9.0.2", id = "com.example.other")), "9.0.2") }.let { assertTrue("another app" in it.message!!, it.message) }
        assertFailsWith<IOException> { MacUpdate.unpack(zip(app("older", "9.0.1")), "9.0.2") }.let { assertTrue("9.0.1" in it.message!!, it.message) }
        val changed = app("changed", "9.0.2")
        File(changed, "Contents/MacOS/HyperStream").appendText("echo more\n")
        assertFailsWith<IOException> { MacUpdate.unpack(zip(changed), "9.0.2") }.let { assertTrue("damaged" in it.message!!, it.message) }
        val broken = File(dir, "updates/9.0.2/broken.zip").apply { writeText("not a zip") }
        assertFailsWith<IOException> { MacUpdate.unpack(broken, "9.0.2") }
        assertFalse(File(dir, "updates/9.0.2/unpacked").exists(), "nothing is left to install")
    }

    @Test
    fun onlyWhereTheAppCanBeReplaced() {
        val app = app("Applications", "9.0.1")
        assertTrue(MacUpdate.canReplace(app))
        app.parentFile.setWritable(false)
        try { assertFalse(MacUpdate.canReplace(app)) } finally { app.parentFile.setWritable(true) }
        assertFalse(MacUpdate.canReplace(app("AppTranslocation/1234/d", "9.0.1")))
    }
}
