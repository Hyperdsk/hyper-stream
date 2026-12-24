package com.lagradost.cloudstream4.desktop.update

import com.lagradost.cloudstream4.desktop.Platform
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Updates the Mac app in place, with no disk image to open and drag from. The new version is
 * unpacked and checked while the app runs; a small shell script then swaps the two once the app has
 * quit, and opens the new one when the user chose to restart.
 *
 * macOS checks apps that a browser marked as downloaded. The app's own downloads aren't marked, so
 * an update opens without the warning the first install shows.
 */
object MacUpdate {
    private const val BUNDLE_ID = "com.lagradost.cloudstream4.desktop"

    /** The running .app; null when run from Gradle. */
    private val installed: File? = System.getProperty("jpackage.app-path")?.let(::File)
        ?.parentFile?.parentFile?.parentFile?.takeIf { it.name.endsWith(".app") }

    /** False where the app can't be replaced: opened from the disk image or a folder of another user. */
    val supported: Boolean by lazy { Platform.isMac && installed != null && canReplace(installed) }

    internal fun canReplace(app: File): Boolean =
        // macOS runs an app that was never moved out of Downloads from a read-only copy elsewhere
        "/AppTranslocation/" !in app.path && app.canWrite() && app.absoluteFile.parentFile?.canWrite() == true

    @Volatile
    private var ready: File? = null
    @Volatile
    private var reopen = false
    private var hooked = false

    val isReady: Boolean get() = ready?.exists() == true

    private val _quitRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** The app quits when this emits; the update goes in after. */
    val quitRequests: SharedFlow<Unit> = _quitRequests

    /** Unpacks and checks the update in [zip]. It's put in place when the app quits, however it does. */
    @Synchronized
    fun prepare(zip: File, version: String) {
        val app = installed ?: throw IOException("This copy of the app can't update itself.")
        ready = null
        ready = unpack(zip, version)
        if (hooked) return
        hooked = true
        Runtime.getRuntime().addShutdownHook(Thread {
            ready?.takeIf { it.exists() }?.let { swapAfter(ProcessHandle.current().pid(), app, it, failedMark(it), reopen) }
        })
    }

    fun restart() {
        reopen = true
        _quitRequests.tryEmit(Unit)
    }

    /** The mark is beside the versions' folders, where [UpdateChecker.takeFailedInstall] looks. */
    private fun failedMark(new: File) = File(new.parentFile.parentFile.parentFile, UpdateChecker.FAILED_MARK)

    /** The checked app from [zip], unpacked beside it. */
    internal fun unpack(zip: File, version: String): File {
        val folder = File(zip.parentFile, "unpacked")
        folder.deleteRecursively()
        folder.mkdirs()
        try {
            run("The update couldn't be unpacked.", "/usr/bin/ditto", "-x", "-k", zip.path, folder.path)
            val app = folder.listFiles().orEmpty().singleOrNull { it.name.endsWith(".app") }
                ?: throw IOException("The update has no app in it.")
            fun info(key: String) =
                run("The update's app is incomplete.", "/usr/libexec/PlistBuddy", "-c", "Print :$key", File(app, "Contents/Info.plist").path)
            if (info("CFBundleIdentifier") != BUNDLE_ID) throw IOException("The update is for another app.")
            info("CFBundleShortVersionString").let { if (it != version) throw IOException("The update is version $it, not $version.") }
            // Every file as it was when the app was built: nothing was lost in unpacking
            run("The update's app is damaged.", "/usr/bin/codesign", "--verify", "--deep", "--strict", app.path)
            return app
        } catch (t: Throwable) {
            folder.deleteRecursively()
            throw t
        }
    }

    private fun run(problem: String, vararg command: String): String {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText().trim()
        if (!process.waitFor(2, TimeUnit.MINUTES) || process.exitValue() != 0) throw IOException("$problem ${output.take(200)}".trim())
        return output
    }

    /**
     * Copies the new app beside the old one first, as that can fail (a full disk). After that there
     * are only renames, and the old app goes back if the last one fails.
     */
    private val swapScript = """
        pid=${'$'}1 app=${'$'}2 new=${'$'}3 failed=${'$'}4 reopen=${'$'}5
        tries=0
        while kill -0 "${'$'}pid" 2>/dev/null; do
          tries=${'$'}((tries + 1))
          [ ${'$'}tries -gt 300 ] && exit 1
          sleep 0.2
        done
        rm -rf "${'$'}app.new" "${'$'}app.old"
        if mv "${'$'}new" "${'$'}app.new" && mv "${'$'}app" "${'$'}app.old"; then
          if mv "${'$'}app.new" "${'$'}app"; then
            rm -rf "${'$'}app.old"
          else
            mv "${'$'}app.old" "${'$'}app"
            touch "${'$'}failed"
          fi
        else
          touch "${'$'}failed"
        fi
        rm -rf "${'$'}app.new"
        [ "${'$'}reopen" = true ] && open "${'$'}app"
        exit 0
    """.trimIndent()

    /** Starts the script that waits for [pid] to end, then puts [new] in [app]'s place. It outlives this app. */
    internal fun swapAfter(pid: Long, app: File, new: File, failed: File, reopen: Boolean): Process =
        ProcessBuilder("/bin/sh", "-c", swapScript, "update", "$pid", app.path, new.path, failed.path, "$reopen")
            .directory(File("/"))
            .redirectInput(File("/dev/null"))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
}
