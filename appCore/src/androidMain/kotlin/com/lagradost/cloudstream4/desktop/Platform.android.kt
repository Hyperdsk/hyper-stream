package com.lagradost.cloudstream4.desktop

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File

actual object Platform {
    actual val isTv: Boolean get() = AndroidHost.isTv
    actual val isTouch: Boolean get() = !AndroidHost.isTv
    // The device's, not this window's: half a tablet's screen isn't a phone
    actual val isPhone: Boolean get() = isTouch && Resources.getSystem().configuration.smallestScreenWidthDp < 600
    actual val canOpenFolders: Boolean = false

    actual val description: String
        get() = "Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}"

    actual val appVersion: String
        get() = runCatching {
            AndroidHost.context.packageManager
                .getPackageInfo(AndroidHost.context.packageName, 0)
                .versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "0.0.0"

    actual val updateTarget: UpdateTarget = UpdateTarget.Android

    actual fun openUrl(url: String): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        (AndroidHost.activity ?: AndroidHost.context).startActivity(intent)
    }.isSuccess

    actual fun openFolder(folder: File) = Unit

    actual fun revealFile(file: File) = Unit

    // Android's own installer does it
    actual val updatesItself: Boolean = false
    actual val updateReady: Boolean = false
    actual fun restartToUpdate() = Unit

    /**
     * Android's package installer reads the APK through a content:// uri, so it's shared from the
     * app's private updates folder. Without permission to install unknown apps, this opens the
     * system switch first; the user then taps Update again.
     */
    actual suspend fun installUpdate(file: File, version: String): Boolean = withContext(Dispatchers.Main) {
        val context = AndroidHost.activity ?: AndroidHost.context
        if (!context.packageManager.canRequestPackageInstalls()) {
            val packageUri = Uri.parse("package:${context.packageName}")
            val opened = listOf(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
            ).any { intent ->
                runCatching {
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
            }
            // Not installed yet: reported as a failure with what to do, not as an install under way
            // (which showed "Follow the Android prompt" beside this). The download is kept for the retry
            if (opened) throw java.io.IOException("Allow installs from Hyper Stream in the settings that opened, then try again.")
            return@withContext false
        }
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            }
            context.startActivity(intent)
        }.isSuccess
    }

    /**
     * Opens the system folder picker. Android only lets apps write to shared folders such as
     * Downloads after "all files access" (Android 11+) or the storage permission (Android 9 and
     * older), so that is asked for first.
     */
    actual suspend fun chooseFolder(title: String): File? {
        if (!hasDownloadFolderAccess()) {
            if (requestDownloadFolderAccess()) {
                DesktopToasts.show("Allow access to files, then choose the folder again.")
            } else {
                DesktopToasts.show("This version of Android doesn't allow choosing a folder. Downloads stay in the app's own storage.")
            }
            return null
        }
        val uri = AndroidHost.pickFolder() ?: return null
        // Keep access across restarts for the folder the user picked
        runCatching {
            AndroidHost.context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        return fileForTreeUri(uri)?.takeIf { it.isDirectory && it.canWrite() } ?: run {
            DesktopToasts.show("Choose a folder on this device, not a cloud drive.")
            null
        }
    }

    /** The system file picker. Returns null when cancelled, when there is no picker, or the file is too large. */
    actual suspend fun openFile(title: String, maxBytes: Int): Pair<String, ByteArray>? {
        val uri = AndroidHost.pickFile() ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val resolver = AndroidHost.context.contentResolver
                val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: uri.lastPathSegment ?: "subtitle"
                val bytes = resolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        if (out.size() > maxBytes) return@runCatching null
                    }
                    out.toByteArray()
                } ?: return@runCatching null
                name to bytes
            }.getOrNull()
        }
    }

    /** Public Downloads/hyperstream when Android allows it, otherwise the app's own Downloads folder. */
    actual fun defaultDownloadFolder(moveOld: Boolean): File {
        val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (hasDownloadFolderAccess() && publicDownloads != null) {
            return File(publicDownloads, "hyperstream")
        }
        val own = AndroidHost.context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(AndroidHost.context.filesDir, "Downloads")
        return File(own, "hyperstream")
    }

    actual val downloadFolderNeedsAccess: Boolean
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> !Environment.isExternalStorageManager()
            // Android 10 can't be granted all-files access, so it uses the app's own folder
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> false
            else -> !hasDownloadFolderAccess()
        }

    actual fun requestDownloadFolderAccess(): Boolean {
        val activity = AndroidHost.activity ?: return false
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> runCatching {
                activity.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:${activity.packageName}"),
                    )
                )
            }.recoverCatching {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }.isSuccess
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.P -> {
                activity.requestPermissions(
                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                    4001,
                )
                true
            }
            else -> false
        }
    }

    actual val storageRevision: StateFlow<Int> get() = AndroidHost.storageRevision

    actual fun dataFolder(): File = AndroidHost.context.filesDir

    actual val playerMissing: PlayerMissing? = null

    private fun hasDownloadFolderAccess(): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> false
        else -> ContextCompat.checkSelfPermission(AndroidHost.context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(AndroidHost.context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    /** Turns a SAF tree into a normal path, for the file-based downloader and player. */
    private fun fileForTreeUri(uri: Uri): File? = runCatching {
        val id = DocumentsContract.getTreeDocumentId(uri)
        val root = when (uri.authority) {
            "com.android.externalstorage.documents" -> {
                val volume = id.substringBefore(':')
                val relative = id.substringAfter(':', "")
                val rootDir = if (volume.equals("primary", ignoreCase = true)) {
                    Environment.getExternalStorageDirectory()
                } else {
                    // Removable storage: its volume id is its folder name under /storage
                    File("/storage", volume)
                }
                if (relative.isBlank()) rootDir else File(rootDir, relative)
            }
            // Some file managers return Downloads as a raw path
            "com.android.providers.downloads.documents" -> File(id.removePrefix("raw:"))
            else -> null
        }
        root?.takeIf { it.isDirectory }
    }.getOrNull()
}
