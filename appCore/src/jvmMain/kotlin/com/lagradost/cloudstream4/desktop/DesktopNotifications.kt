package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.shows.ShowTracker
import java.awt.KeyboardFocusManager
import java.awt.SystemTray
import java.awt.TrayIcon
import java.util.concurrent.TimeUnit

/** New episodes on a computer: a message in the app while it's in front, otherwise the system's notification. */
object DesktopNotifications : ShowTracker.Notifier {
    override fun notify(title: String, text: String, apiName: String, url: String) {
        if (KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow != null) return DesktopToasts.show("$title: $text")
        val os = System.getProperty("os.name").lowercase()
        runCatching {
            when {
                os.contains("mac") -> run("osascript", "-e", "on run argv", "-e", "display notification (item 2 of argv) with title \"Hyper Stream\" subtitle (item 1 of argv)", "-e", "end run", title, text)
                os.contains("win") -> tray(title, text)
                else -> run("notify-send", "--app-name=Hyper Stream", "--", title, text)
            }
        }.onFailure { System.err.println("Couldn't show a notification: $it") }
    }

    private fun run(vararg command: String) {
        // The text goes in as arguments, never as part of a script
        ProcessBuilder(*command).redirectErrorStream(true).start().waitFor(5, TimeUnit.SECONDS)
    }

    private fun tray(title: String, text: String) {
        if (!SystemTray.isSupported()) return
        val image = javax.imageio.ImageIO.read(Thread.currentThread().contextClassLoader.getResource("app-icon.png"))
        val icon = TrayIcon(image, "Hyper Stream").apply { isImageAutoSize = true }
        SystemTray.getSystemTray().add(icon)
        icon.displayMessage(title, text, TrayIcon.MessageType.NONE)
        // Windows drops the message when its icon goes
        Thread { Thread.sleep(15_000); runCatching { SystemTray.getSystemTray().remove(icon) } }.apply { isDaemon = true }.start()
    }
}
