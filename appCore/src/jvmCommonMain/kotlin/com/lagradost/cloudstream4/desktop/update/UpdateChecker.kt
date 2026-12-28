package com.lagradost.cloudstream4.desktop.update

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.UpdateTarget
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class UpdateAsset(
    val name: String,
    val url: String,
    val size: Long,
    val digest: String?,
)

data class UpdateRelease(
    val version: String,
    val tag: String,
    val name: String,
    val notes: String,
    val pageUrl: String,
    val asset: UpdateAsset,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val currentVersion: String) : UpdateState
    data class Available(val release: UpdateRelease, val currentVersion: String) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * Checks GitHub's releases for the newest build this platform can install. Releases are matched
 * by their asset names, so an Android-only release is never offered to the Mac, Windows or Linux
 * app, even though all of them share the same repository.
 */
object UpdateChecker {
    private const val REPO = "Hyperdsk/hyper-stream"
    private const val RELEASES_URL = "https://api.github.com/repos/$REPO/releases?per_page=30"
    private const val DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"
    private const val CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val checkLock = Mutex()

    /** An update being downloaded, or how the last download ended; null when there's none. */
    data class Download(
        val release: UpdateRelease,
        val progress: Float? = 0f,
        val running: Boolean = true,
        val error: String? = null,
        /** Downloaded and checked: [installReady] installs it. The Mac app also does when it quits. */
        val ready: Boolean = false,
        /** Installing, not only downloading, so a retry goes on from there. */
        val installing: Boolean = false,
        /** The popup says how this went. False for one started in Settings, whose page does, or once it's dismissed. */
        val popup: Boolean = false,
    ) {
        val version: String get() = release.version
    }

    private val _download = MutableStateFlow<Download?>(null)
    val download: StateFlow<Download?> = _download.asStateFlow()

    private val _offered = MutableStateFlow<UpdateRelease?>(null)
    /** A new version to ask the user about. */
    val offered: StateFlow<UpdateRelease?> = _offered.asStateFlow()
    private var lastOffered: String? = null

    /** Asks about [release], once each time the app runs; not when it's already being downloaded. */
    fun offer(release: UpdateRelease) {
        if (lastOffered == release.version || _download.value?.version == release.version) return
        lastOffered = release.version
        _offered.value = release
    }

    fun dismissOffer() {
        _offered.value = null
    }

    // The app's, not a screen's: leaving Settings mustn't stop a download halfway
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    internal fun showReady(release: UpdateRelease) {
        _download.value = Download(release, progress = null, running = false, ready = true, popup = true)
    }

    /** Stops the popup about the download; Settings still has it. */
    fun dismissDownload() = _download.update { it?.copy(popup = false) }

    /** Installs the update that's [Download.ready]. */
    fun installReady() {
        val ready = _download.value?.takeIf { it.ready } ?: return
        if (Platform.updateReady) Platform.restartToUpdate() else startDownload(ready.release, ready.popup, install = true)
    }

    fun retry() {
        _download.value?.let { startDownload(it.release, it.popup, it.installing) }
    }

    /**
     * Downloads [release] in the background, then installs it. From the [popup] it asks again first:
     * the user has gone on with something else, and an installer would open over it. A second tap
     * while one runs does nothing; a file that's already downloaded is used again.
     */
    @Synchronized
    fun startDownload(release: UpdateRelease, popup: Boolean = false, install: Boolean = !popup) {
        if (downloadJob?.isActive == true) return
        _download.value = Download(release, installing = install, popup = popup)
        downloadJob = downloadScope.launch {
            // The Mac app only gets it ready, which needs no answer yet
            val installNow = install || Platform.updatesItself
            val result = downloadAndInstall(release, installNow) { value -> _download.update { it?.copy(progress = value) } }
            if (result.isSuccess && (Platform.updateReady || !installNow)) {
                showReady(release)
            } else if (result.isSuccess) {
                _download.value = null
                com.lagradost.cloudstream4.desktop.DesktopToasts.show(
                    if (Platform.updateTarget == UpdateTarget.Android) "Follow the Android prompt to finish updating."
                    else "Opening the downloaded update. Follow the system prompt to finish."
                )
            } else {
                _download.value = Download(
                    release, progress = null, running = false, installing = install, popup = popup,
                    error = result.exceptionOrNull()?.message ?: "The update couldn't be downloaded.",
                )
            }
        }
    }

    /** Left in the updates folder when a prepared update couldn't take the app's place. */
    internal const val FAILED_MARK = "failed"

    private val updatesFolder get() = File(com.lagradost.cloudstream4.desktop.data.AppDirs.root, "updates")

    /** Whether the last update couldn't be put in place, so this is still the old version. True only once. */
    fun takeFailedInstall(updates: File = updatesFolder): Boolean = File(updates, FAILED_MARK).delete()

    /**
     * Deletes installers for this version or older, once they're installed: an APK left in the
     * app's files (27 MB) would also put the app over Android's 25 MB backup limit.
     */
    fun removeInstalledDownloads(updates: File = updatesFolder, current: String = currentVersion) {
        updates.listFiles()
            ?.filter { !isNewer(it.name, current) }
            ?.forEach { it.deleteRecursively() }
    }

    /**
     * A download from this project's own GitHub releases, the only place updates come from.
     * Checked as the URL that will be fetched: "../" segments are resolved first, so
     * ".../releases/download/../../../../other/repo/..." doesn't pass.
     */
    fun isOwnDownload(url: String): Boolean =
        url.toHttpUrlOrNull()?.toString()?.startsWith(DOWNLOAD_PREFIX) == true

    /** The installed version, read from the APK on Android and from the app jar's manifest on desktop. */
    val currentVersion: String get() = Platform.appVersion

    /** Time until the six-hour automatic check is due, for the background check loop. */
    fun millisUntilAutomaticCheck(): Long {
        val last = SettingsStore.state.value.lastUpdateCheckAt
        return (CHECK_INTERVAL_MS - (System.currentTimeMillis() - last))
            .coerceIn(60_000, CHECK_INTERVAL_MS)
    }

    /**
     * Looks for a newer release. Automatic checks are skipped while [SettingsStore] says checking
     * is off, and run at most once every six hours. Manual checks always hit GitHub.
     */
    suspend fun check(automatic: Boolean = false): UpdateState {
        if (automatic) {
            val settings = SettingsStore.state.value
            if (!settings.checkForUpdates) return _state.value
            if (System.currentTimeMillis() - settings.lastUpdateCheckAt < CHECK_INTERVAL_MS) return _state.value
        }

        return checkLock.withLock {
            _state.value = UpdateState.Checking
            val result = try {
                val release = fetchLatest()
                SettingsStore.update { it.copy(lastUpdateCheckAt = System.currentTimeMillis()) }
                if (release != null && isNewer(release.version, currentVersion)) {
                    UpdateState.Available(release, currentVersion)
                } else {
                    UpdateState.UpToDate(currentVersion)
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                UpdateState.Failed(friendlyError(t))
            }
            _state.value = result
            result
        }
    }

    private suspend fun fetchLatest(): UpdateRelease? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(RELEASES_URL)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "HyperStream/${currentVersion}")
            .build()
        val client = app.baseClient.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException(
                    when (response.code) {
                        403, 429 -> "GitHub's update check limit was reached. Try again later."
                        else -> "GitHub answered with HTTP ${response.code}."
                    }
                )
            }
            val json = jsonMapper.readTree(response.body.string())
            newestRelease(compatibleReleases(json, Platform.updateTarget, Platform.updatesItself))
        }
    }

    /**
     * The newest release with an asset this platform can install. Drafts, prereleases and releases
     * without a matching asset are skipped. An app that [updatesItself] takes the .zip.
     */
    internal fun compatibleReleases(json: JsonNode, target: UpdateTarget, updatesItself: Boolean = false): List<UpdateRelease> {
        if (!json.isArray) return emptyList()
        return json.mapNotNull { node ->
            if (node.path("draft").asBoolean(false) || node.path("prerelease").asBoolean(false)) {
                return@mapNotNull null
            }
            val tag = node.path("tag_name").asText("").trim()
            val version = versionFromTag(tag) ?: return@mapNotNull null
            val asset = assetFor(node.path("assets"), target, updatesItself) ?: return@mapNotNull null
            UpdateRelease(
                version = version,
                tag = tag,
                name = node.path("name").asText("").ifBlank { "Hyper Stream $version" },
                notes = changesOnly(node.path("body").asText("")),
                pageUrl = node.path("html_url").asText(""),
                asset = asset,
            )
        }
    }

    /** The "## Changes" part of a release's notes: the rest tells GitHub visitors which file to download. */
    internal fun changesOnly(notes: String): String {
        val lines = notes.lines()
        val start = lines.indexOfFirst { it.trimStart().startsWith("#") && it.trim().trimStart('#').trim().equals("Changes", ignoreCase = true) }
        if (start < 0) return notes.trim()
        val end = (start + 1 until lines.size).firstOrNull { lines[it].trimStart().startsWith("#") } ?: lines.size
        return lines.subList(start + 1, end).joinToString("\n").trim()
    }

    internal fun newestRelease(releases: List<UpdateRelease>): UpdateRelease? =
        releases.maxWithOrNull(compareBy { versionValue(it.version) })

    internal fun assetFor(assets: JsonNode, target: UpdateTarget, updatesItself: Boolean = false): UpdateAsset? {
        val patterns = when (target) {
            UpdateTarget.Android -> listOf(Regex("""-android-and-tv\.apk$""", RegexOption.IGNORE_CASE))
            UpdateTarget.MacAppleSilicon -> listOf(
                Regex("""-macos-apple-silicon\.dmg$""", RegexOption.IGNORE_CASE),
                Regex("""-macos-apple-silicon\.zip$""", RegexOption.IGNORE_CASE),
            )
            UpdateTarget.MacIntel -> listOf(
                Regex("""-macos-intel\.dmg$""", RegexOption.IGNORE_CASE),
                Regex("""-macos-intel\.zip$""", RegexOption.IGNORE_CASE),
            )
            UpdateTarget.Windows -> listOf(
                Regex("""-windows-x64\.msi$""", RegexOption.IGNORE_CASE),
                Regex("""-windows-x64-portable\.zip$""", RegexOption.IGNORE_CASE),
            )
            // A copy unpacked by hand updates with the same kind of file: an installer would put a second copy elsewhere
            UpdateTarget.WindowsPortable -> listOf(Regex("""-windows-x64-portable\.zip$""", RegexOption.IGNORE_CASE))
            UpdateTarget.Linux -> listOf(
                Regex("""-linux-x64\.deb$""", RegexOption.IGNORE_CASE),
                Regex("""-linux-x64\.tar\.gz$""", RegexOption.IGNORE_CASE),
            )
            // Unpacked by hand, or a system without Debian packages (Fedora, Arch...)
            UpdateTarget.LinuxPortable -> listOf(Regex("""-linux-x64\.tar\.gz$""", RegexOption.IGNORE_CASE))
            UpdateTarget.LinuxFlatpak -> listOf(Regex("""-linux-x64\.flatpak$""", RegexOption.IGNORE_CASE))
        }
        // The .zip after the installer in the lists above, for when there's only one of them
        for (pattern in if (updatesItself) patterns.reversed() else patterns) {
            val match = assets.firstOrNull { pattern.containsMatchIn(it.path("name").asText("")) }
                ?: continue
            return UpdateAsset(
                name = match.path("name").asText(""),
                url = match.path("browser_download_url").asText(""),
                size = match.path("size").asLong(0),
                digest = match.path("digest").asText("").takeIf { it.isNotBlank() },
            )
        }
        return null
    }

    internal fun versionFromTag(tag: String): String? {
        val match = Regex("""^v?(\d+)\.(\d+)\.(\d+)(?:[.\-+].*)?$""").find(tag.trim()) ?: return null
        return "${match.groupValues[1]}.${match.groupValues[2]}.${match.groupValues[3]}"
    }

    internal fun isNewer(remote: String, current: String): Boolean {
        val remoteValue = versionValue(remote) ?: return false
        val currentValue = versionValue(current) ?: return true
        return remoteValue > currentValue
    }

    private fun versionValue(version: String): Long? {
        val match = Regex("""(\d+)\.(\d+)\.(\d+)""").find(version) ?: return null
        val (major, minor, patch) = match.destructured
        return major.toLongOrNull()?.times(1_000_000)
            ?.plus((minor.toLongOrNull() ?: return null) * 1_000)
            ?.plus(patch.toLongOrNull() ?: return null)
    }

    /**
     * Downloads [release]'s installer into the app's updates folder, verifies its size and the
     * SHA-256 GitHub lists for it, then hands it to the platform installer unless [install] is false. A release GitHub lists
     * no SHA-256 for isn't installed: nothing would show that the file is the one published. Android opens the package
     * installer; desktop opens the downloaded .dmg/.msi/.deb with the system, or gets the update
     * ready to go in when the app quits (see [Platform.updatesItself]).
     */
    suspend fun downloadAndInstall(
        release: UpdateRelease,
        install: Boolean = true,
        onProgress: (Float?) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isOwnDownload(release.asset.url)) {
            return@withContext Result.failure(IOException("The update link doesn't point at this project's GitHub release."))
        }
        if (expectedSha256(release.asset.digest) == null) {
            return@withContext Result.failure(
                IOException("GitHub lists no checksum for this update, so it can't be checked. Download it from the release page instead.")
            )
        }
        val safeName = release.asset.name.substringAfterLast('/')
            .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .ifBlank { "HyperStream-${release.version}" }
        val updates = updatesFolder
        updates.listFiles()?.filter { it.name != release.version }?.forEach { it.deleteRecursively() }
        val folder = File(updates, release.version)
        folder.mkdirs()
        val target = File(folder, safeName)

        try {
            // If Android sent the user to grant install permission, the APK is still here; reuse it
            // instead of downloading the whole release again when they tap Update.
            val alreadyDownloaded = target.isFile && target.length() > 0 &&
                (release.asset.size <= 0 || target.length() == release.asset.size) &&
                matchesDigest(target, release.asset.digest)
            if (!alreadyDownloaded) {
                target.delete()
                val request = Request.Builder()
                    .url(release.asset.url)
                    .header("User-Agent", "HyperStream/${currentVersion}")
                    .build()
                val client = app.baseClient.newBuilder().callTimeout(10, TimeUnit.MINUTES).build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("The update download answered with HTTP ${response.code}.")
                    val body = response.body
                    val total = body.contentLength().takeIf { it > 0 } ?: release.asset.size
                    var copied = 0L
                    var lastReported = 0L
                    body.byteStream().use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                copied += read
                                val report = total > 0 && copied - lastReported >= 256 * 1024
                                if (report || copied == total) {
                                    lastReported = copied
                                    onProgress(if (total > 0) (copied.toFloat() / total).coerceIn(0f, 1f) else null)
                                }
                            }
                        }
                    }
                }
                if (release.asset.size > 0 && target.length() != release.asset.size) {
                    throw IOException("The update download was incomplete.")
                }
                if (!matchesDigest(target, release.asset.digest)) {
                    throw IOException("The update file didn't match its checksum.")
                }
            }
            onProgress(1f)
        } catch (t: kotlinx.coroutines.CancellationException) {
            target.delete()
            throw t
        } catch (t: Throwable) {
            target.delete()
            return@withContext Result.failure(t)
        }

        if (!install) return@withContext Result.success(Unit)

        // Keep the verified file if the system couldn't open it: the user can open it from the
        // path in the message, and tapping Update again retries without another large download.
        val opened = try {
            Platform.installUpdate(target, release.version)
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            return@withContext Result.failure(t)
        }
        if (!opened) {
            return@withContext Result.failure(
                IOException("The update downloaded to ${target.absolutePath}, but its installer couldn't be opened.")
            )
        }
        Result.success(Unit)
    }

    /** The SHA-256 in GitHub's "sha256:<hex>" digest, or null when it lists none. */
    private fun expectedSha256(digest: String?): String? = digest
        ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
        ?.substringAfter(':')
        ?.takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }

    /** False without a checksum to compare: an unchecked file is never taken as the update. */
    private fun matchesDigest(file: File, digest: String?): Boolean {
        val expected = expectedSha256(digest) ?: return false
        return sha256(file).equals(expected, ignoreCase = true)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun friendlyError(t: Throwable): String {
        val message = t.message?.takeIf { it.isNotBlank() }
        return when (t) {
            is java.net.UnknownHostException -> "Couldn't reach GitHub. Check the internet connection."
            is java.net.SocketTimeoutException -> "GitHub took too long to answer. Try again."
            else -> message ?: "Couldn't check for updates."
        }
    }
}
