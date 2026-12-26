package com.lagradost.cloudstream4.desktop

import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** The release builds that have their own downloadable update. */
enum class UpdateTarget {
    Android,
    MacAppleSilicon,
    MacIntel,
    Windows,
    /** The portable .zip, unpacked by hand. */
    WindowsPortable,
    Linux,
    /** The portable .tar.gz, or a Linux without Debian packages. */
    LinuxPortable,
    LinuxFlatpak;

    /** Nothing to run: the update is shown in its folder. */
    val portable: Boolean get() = this == WindowsPortable || this == LinuxPortable || this == LinuxFlatpak
}

/** What differs between the Mac app and the Android phone and TV app, outside the player. */
expect object Platform {
    /** Running on a TV, driven by a remote: bigger focus highlights, no touch gestures. */
    val isTv: Boolean

    /** Running on a phone or tablet with a touch screen. */
    val isTouch: Boolean

    /** A phone, however its window is sized: the device's own short side is under 600 points. */
    val isPhone: Boolean

    /** For the About line in Settings. */
    val description: String

    /** The installed app's version, as shown in the store and the update check. */
    val appVersion: String

    /** Which release asset this build can install. */
    val updateTarget: UpdateTarget

    /** Desktop apps can open folders in the file manager; Android can't. */
    val canOpenFolders: Boolean

    /** Opens a web page in the browser. Returns false when nothing could open it. */
    fun openUrl(url: String): Boolean
    fun openFolder(folder: File)

    /** Shows [file] selected in the file manager, or opens it with another app on Android. */
    fun revealFile(file: File)

    /** Starts the downloaded update's installer, or opens the system prompt that allows it. Where [updatesItself], gets it [updateReady] instead. */
    suspend fun installUpdate(file: File, version: String): Boolean

    /** The app can put an update in its own place, without an installer: the Mac app, in a folder it can change. */
    val updatesItself: Boolean

    /** An update is unpacked and checked, and goes in when the app quits. */
    val updateReady: Boolean

    /** Quits, puts the update in place and opens the app again. */
    fun restartToUpdate()

    /** Asks for a folder, or returns null when cancelled or not supported. */
    suspend fun chooseFolder(title: String): File?

    /** Asks for a file and reads it: its name and contents, up to [maxBytes]. Null when cancelled or too large. */
    suspend fun openFile(title: String, maxBytes: Int): Pair<String, ByteArray>?

    /**
     * Where downloads go unless the user picks another folder. With [moveOld], a folder from before
     * it was renamed is moved to the new name first: only as the app starts, before the list of
     * downloads is in use, as the files' paths change.
     */
    fun defaultDownloadFolder(moveOld: Boolean = false): File

    /** True when Android needs extra access before the default Downloads folder can be used. */
    val downloadFolderNeedsAccess: Boolean

    /** Asks the system for access to the default Downloads folder. Returns true when a prompt was shown. */
    fun requestDownloadFolderAccess(): Boolean

    /** Changes when folder access may have changed, so screens showing the download folder refresh. */
    val storageRevision: StateFlow<Int>

    /** The app's data folder: settings, history, extensions. */
    fun dataFolder(): File

    /** Shown in the player when no video player could be started. Null when that can't happen. */
    val playerMissing: PlayerMissing?
}

data class PlayerMissing(val title: String, val message: String, val action: String, val url: String)
