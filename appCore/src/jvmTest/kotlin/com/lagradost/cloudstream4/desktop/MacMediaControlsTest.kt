package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.player.MacMediaControls
import com.lagradost.cloudstream4.desktop.player.MediaCommands
import com.lagradost.cloudstream4.desktop.player.NowPlaying
import org.junit.Assume.assumeTrue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Mac's Now Playing, for real: what the system gets, and its commands coming back. Needs a Mac with a screen. */
class MacMediaControlsTest {
    @Test
    fun theSystemShowsTheTitleAndItsCommandsArrive() {
        assumeTrue(System.getProperty("os.name").contains("Mac") && !java.awt.GraphicsEnvironment.isHeadless() && System.getenv("CI") == null)
        java.awt.Toolkit.getDefaultToolkit()
        val asked = CopyOnWriteArrayList<String>()
        val commands = object : MediaCommands {
            override fun play() { asked += "play" }
            override fun pause() { asked += "pause" }
            override fun toggle() { asked += "toggle" }
            override fun next() { asked += "next" }
            override fun previous() { asked += "previous" }
            override fun seekTo(ms: Long) { asked += "seekTo $ms" }
            override fun seekBy(ms: Long) { asked += "seekBy $ms" }
        }
        val controls = MacMediaControls()
        // A poster from the network's stand-in, so the artwork's block runs too
        val png = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(java.awt.image.BufferedImage(60, 90, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/p.png") { ex -> ex.sendResponseHeaders(200, png.size.toLong()); ex.responseBody.use { it.write(png) } }
            start()
        }
        try {
            controls.show(NowPlaying("Vibe — آواز", "S1:E2", "http://127.0.0.1:${server.address.port}/p.png", null, 3_600_000, 60_000, true, 1f, true, false, 15_000), commands)
            fun wait(what: String, check: () -> Boolean) { val end = System.currentTimeMillis() + 5_000; while (!check()) { check(System.currentTimeMillis() < end) { "never: $what" }; Thread.sleep(30) } }
            wait("title") { controls.titleShown() == "Vibe — آواز" }
            Thread.sleep(800)
            listOf("toggle:", "pause:", "next:", "forward:", "backward:").forEach(controls::press)
            assertEquals(listOf("toggle", "pause", "next", "seekBy 15000", "seekBy -15000"), asked.toList())
            controls.hide()
            wait("gone") { controls.titleShown() == null }
        } finally {
            server.stop(0)
        }
    }
}
