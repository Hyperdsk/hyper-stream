package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.update.MacUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File
import java.net.URI

actual object Platform {
    private val os = System.getProperty("os.name").orEmpty().lowercase()
    val isMac = os.contains("mac")

    /** Tests set this to check the TV layout and moving around with a remote. Computers are never a TV. */
    internal var tvInTests = false
    actual val isTv: Boolean get() = tvInTests
    /** Tests set this to check what only phones and tablets show. */
    internal var touchInTests = false
    actual val isTouch: Boolean get() = touchInTests
    actual val isPhone: Boolean get() = touchInTests
    actual val canOpenFolders: Boolean = true

    actual val description: String
        get() = "Java ${System.getProperty("java.version")} · ${System.getProperty("os.name")} ${System.getProperty("os.arch")}"

    /**
     * Set in the appCore jar's manifest by Gradle, from -PappVersion (see build.gradle.kts). "dev"
     * when it's missing, rather than a made-up release number that would never change.
     */
    actual val appVersion: String
        get() = Platform::class.java.`package`?.implementationVersion?.takeIf { it.isNotBlank() } ?: "dev"

    actual val updateTarget: UpdateTarget by lazy {
        val arch = System.getProperty("os.arch").orEmpty().lowercase()
        // Where the packaged app's launcher is (jpackage sets this); null when run from Gradle
        val launcher = System.getProperty("jpackage.app-path")?.let(::File)
        when {
            isMac && (arch.contains("aarch64") || arch.contains("arm64")) -> UpdateTarget.MacAppleSilicon
            isMac -> UpdateTarget.MacIntel
            os.contains("win") -> {
                // The .msi installs under Program Files; anywhere else is the portable .zip
                val programFiles = listOfNotNull(System.getenv("ProgramFiles"), System.getenv("ProgramW6432"), System.getenv("LOCALAPPDATA"))
                val installed = launcher == null || programFiles.any { launcher.absolutePath.startsWith(it, ignoreCase = true) }
                if (installed) UpdateTarget.Windows else UpdateTarget.WindowsPortable
            }
            System.getenv("FLATPAK_ID") != null -> UpdateTarget.LinuxFlatpak
            else -> {
                // The .deb installs under /opt; an unpacked .tar.gz is anywhere else, and a system
                // without dpkg can't install a .deb at all
                val hasDpkg = File("/usr/bin/dpkg").exists()
                val installed = launcher == null || launcher.absolutePath.startsWith("/opt/")
                if (hasDpkg && installed) UpdateTarget.Linux else UpdateTarget.LinuxPortable
            }
        }
    }

    actual fun openUrl(url: String): Boolean = runCatching { Desktop.getDesktop().browse(URI(url)) }.isSuccess

    actual fun openFolder(folder: File) {
        runCatching { Desktop.getDesktop().open(folder) }
    }

    actual fun revealFile(file: File) {
        runCatching {
            val desktop = Desktop.getDesktop()
            if (desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR)) desktop.browseFileDirectory(file)
            else desktop.open(file.parentFile)
        }
    }

    actual val updatesItself: Boolean get() = MacUpdate.supported
    actual val updateReady: Boolean get() = MacUpdate.isReady
    actual fun restartToUpdate() = MacUpdate.restart()

    /**
     * The Mac app gets the .zip ready to take its place. Otherwise opens the .dmg/.msi/.deb the
     * update checker downloaded, so the system installer takes over. A portable archive has nothing
     * to run: it's shown in its folder, to unpack over the current copy.
     */
    actual suspend fun installUpdate(file: File, version: String): Boolean = withContext(Dispatchers.IO) {
        if (updatesItself && file.extension.equals("zip", ignoreCase = true)) {
            MacUpdate.prepare(file, version)
            return@withContext true
        }
        if (updateTarget.portable) {
            revealFile(file)
            return@withContext true
        }
        val opened = runCatching { Desktop.getDesktop().open(file) }.isSuccess
        if (!opened) runCatching { Desktop.getDesktop().open(file.parentFile) }
        opened
    }

    /** The native folder picker. Returns null when cancelled. */
    actual suspend fun chooseFolder(title: String): File? = withContext(Dispatchers.Main) {
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        try {
            val dialog = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.LOAD)
            dialog.directory = com.lagradost.cloudstream4.desktop.download.DownloadManager.folder.path
            dialog.isVisible = true
            dialog.file?.let { File(dialog.directory, it) }
        } finally {
            System.setProperty("apple.awt.fileDialogForDirectories", "false")
        }
    }

    /** The native file picker. Returns null when cancelled or the file is too large. */
    actual suspend fun openFile(title: String, maxBytes: Int): Pair<String, ByteArray>? {
        val file = withContext(Dispatchers.Main) {
            val dialog = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.LOAD)
            dialog.directory = System.getProperty("user.home")?.let { home -> File(home, "Downloads").takeIf { it.isDirectory }?.path ?: home }
            dialog.isVisible = true
            dialog.file?.let { File(dialog.directory, it) }
        } ?: return null
        return withContext(Dispatchers.IO) {
            if (!file.isFile || file.length() > maxBytes) null else file.name to file.readBytes()
        }
    }

    /**
     * ~/Movies/HyperStream on a Mac; Windows and Linux call that folder Videos. Versions before
     * 1.2.17 used a CloudStream folder, which [moveOld] moves over (DownloadManager then corrects
     * its list); until then it stays in use. Not with a data folder of its own (tests, portable copies): the files
     * there belong to the main app's list.
     */
    actual fun defaultDownloadFolder(moveOld: Boolean): File {
        val home = System.getProperty("user.home")
        val videos = if (isMac) "Movies" else "Videos"
        if (System.getProperty("cloudstream.dataDir") != null) return File(home, "$videos/HyperStream")
        // Windows and Linux also kept using ~/Movies/CloudStream where it existed
        val old = if (File(home, "Movies/CloudStream").isDirectory) "Movies/CloudStream" else "$videos/CloudStream"
        if (moveOld) return dataFolderIn(File(home), "$videos/HyperStream", old)
        val folder = File(home, "$videos/HyperStream")
        return if (!folder.exists() && File(home, old).isDirectory) File(home, old) else folder
    }

    actual val downloadFolderNeedsAccess: Boolean = false

    actual fun requestDownloadFolderAccess(): Boolean = false

    private val storageChanges = MutableStateFlow(0)
    actual val storageRevision: StateFlow<Int> = storageChanges.asStateFlow()

    actual fun dataFolder(): File {
        val home = System.getProperty("user.home")
        return when {
            isMac -> dataFolderIn(File(home, "Library/Application Support"), "HyperStream", "CloudStream")
            os.contains("win") -> dataFolderIn(File(System.getenv("APPDATA") ?: home), "HyperStream", "CloudStream")
            else -> dataFolderIn(File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share"), "hyperstream", "cloudstream")
        }
    }

    /**
     * The app's folder [name] in [base]. Versions before 1.2.12 used [oldName]: that folder is
     * moved over the first time, so updating keeps extensions, history and settings. Should the
     * move fail, the old folder keeps being used rather than starting empty.
     */
    internal fun dataFolderIn(base: File, name: String, oldName: String): File {
        val folder = File(base, name)
        val old = File(base, oldName)
        if (folder.exists() || !old.isDirectory) return folder
        return runCatching {
            // Downloads can move from Movies to Videos, which may not be there yet
            folder.parentFile.mkdirs()
            java.nio.file.Files.move(old.toPath(), folder.toPath())
            folder
        }.getOrElse { old }
    }

    actual val playerMissing: PlayerMissing? = PlayerMissing(
        title = "VLC is needed to play videos",
        message = when {
            isMac -> "Install VLC into your Applications folder, then restart Hyper Stream."
            os.contains("win") -> "Install VLC (the 64-bit version), then restart Hyper Stream."
            else -> "Install VLC from your system's package manager (for example sudo apt install vlc), then restart Hyper Stream."
        },
        action = "Get VLC",
        url = "https://www.videolan.org/vlc/",
    )
}
