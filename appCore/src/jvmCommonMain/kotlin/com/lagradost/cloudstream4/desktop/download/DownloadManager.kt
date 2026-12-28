package com.lagradost.cloudstream4.desktop.download

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.M3u8Helper2
import com.lagradost.cloudstream3.utils.HlsPlaylistParser
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.data.jsonFile
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.SourcePreferences
import com.lagradost.cloudstream4.desktop.ui.parseSourceInfo
import com.lagradost.cloudstream4.desktop.ui.providerByName
import com.lagradost.cloudstream4.desktop.player.SkipStamps
import com.lagradost.cloudstream4.desktop.ui.searchSources
import com.lagradost.cloudstream4.desktop.ui.userMessage
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import okhttp3.ConnectionPool
import okhttp3.Protocol
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class DownloadStatus { Queued, Downloading, Paused, Completed, Failed }

/** The link a download is using, kept so a paused download resumes from the same source. */
data class SavedLink(
    @JsonProperty("source") val source: String,
    @JsonProperty("name") val name: String,
    @JsonProperty("url") val url: String,
    @JsonProperty("referer") val referer: String,
    @JsonProperty("quality") val quality: Int,
    @JsonProperty("headers") val headers: Map<String, String>,
    @JsonProperty("type") val type: ExtractorLinkType,
)

data class DownloadEntry(
    @JsonProperty("id") val id: String,
    @JsonProperty("apiName") val apiName: String,
    @JsonProperty("parentUrl") val parentUrl: String,
    @JsonProperty("title") val title: String,
    @JsonProperty("posterUrl") val posterUrl: String?,
    @JsonProperty("posterHeaders") val posterHeaders: Map<String, String>?,
    @JsonProperty("episodeData") val episodeData: String,
    @JsonProperty("episodeName") val episodeName: String?,
    @JsonProperty("season") val season: Int?,
    @JsonProperty("episode") val episode: Int?,
    @JsonProperty("status") val status: DownloadStatus,
    /** The finished file, or the partial file while downloading. */
    @JsonProperty("filePath") val filePath: String? = null,
    @JsonProperty("bytesDone") val bytesDone: Long = 0,
    @JsonProperty("bytesTotal") val bytesTotal: Long? = null,
    @JsonProperty("segmentsDone") val segmentsDone: Int = 0,
    @JsonProperty("segmentsTotal") val segmentsTotal: Int? = null,
    @JsonProperty("link") val link: SavedLink? = null,
    @JsonProperty("subtitles") val subtitles: List<String> = emptyList(),
    @JsonProperty("error") val error: String? = null,
    @JsonProperty("addedAt") val addedAt: Long = System.currentTimeMillis(),
    /** True when the user picked [link] themselves. Then only that source is used. */
    @JsonProperty("chosen") val chosen: Boolean = false,
    /** Highest quality to pick automatically, in pixels of height. -1 means best, null follows Settings. */
    @JsonProperty("maxQuality") val maxQuality: Int? = null,
    /** Bytes per second, only meaningful while downloading. */
    @JsonProperty("speed") val speed: Long = 0,
    /** Multi-connection downloads: the chunk size and which chunks are finished, for resuming. */
    @JsonProperty("chunkSize") val chunkSize: Long? = null,
    @JsonProperty("doneChunks") val doneChunks: List<Int> = emptyList(),
    /** Connections currently downloading this file. */
    @JsonProperty("connections") val connections: Int = 0,
    /** Watched while downloads clean up after themselves (see SmartDownloads). */
    @JsonProperty("watched") val watched: Boolean? = null,
    /** The kids profile it was downloaded in, which shows only its own. */
    @JsonProperty("profile") val profile: String? = null,
) {
    @get:JsonIgnore
    val playable: PlayableEpisode get() = PlayableEpisode(episodeData, episodeName, season, episode)

    @get:JsonIgnore
    val progress: Float?
        get() = when {
            status == DownloadStatus.Completed -> 1f
            segmentsTotal != null && segmentsTotal > 0 -> segmentsDone.toFloat() / segmentsTotal
            bytesTotal != null && bytesTotal > 0 -> bytesDone.toFloat() / bytesTotal
            else -> null
        }

    @get:JsonIgnore
    val file: File? get() = filePath?.let(::File)

    /** Saved as a folder of playlists and tracks (HLS with separate audio), not one file. */
    @get:JsonIgnore
    val isPackage: Boolean get() = file?.let(HlsPackage::isPackage) == true

    /** Space used on disk, the whole folder for a package. */
    @get:JsonIgnore
    val sizeOnDisk: Long get() = file?.let { f -> if (isPackage) f.parentFile?.listFiles()?.sumOf { it.length() } ?: 0L else f.length() } ?: 0L
}

/** What happened when finished downloads were moved to another folder. */
data class MoveResult(val moved: Int, val skipped: Int, val failed: Int)

/** What the details screen hands over to start a download. */
data class DownloadRequest(
    val apiName: String,
    val parentUrl: String,
    val title: String,
    val posterUrl: String?,
    val posterHeaders: Map<String, String>?,
    val episode: PlayableEpisode,
    /** The source the user picked. Null lets the downloader choose and fall back by itself. */
    val link: SavedLink? = null,
    /** Subtitles found together with [link], saved next to the video. */
    val subtitles: List<SubtitleFile> = emptyList(),
    /** Highest quality to pick automatically when no [link] is given. -1 means best, null follows Settings. */
    val maxQuality: Int? = null,
)

/**
 * Downloads movies and episodes, like the Android app's DownloadManager.
 *
 * Direct files resume with HTTP Range requests. HLS streams use the library's
 * M3u8Helper2.hslLazy (same as Android): best variant with audio, AES-128 decryption, and
 * several segments fetched in parallel but written in order. Subtitles are saved next to the
 * video. DASH and torrents are not downloadable, also like Android.
 */
object DownloadManager {
    /** How many files download at the same time; the rest wait in order. From Settings, 1 to 4. */
    private val maxParallel: Int get() = SettingsStore.state.value.parallelDownloads.coerceIn(1, 4)
    private const val PARALLEL_SEGMENTS = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = jsonFile<List<DownloadEntry>>("downloads.json") { emptyList() }
    private val jobs = ConcurrentHashMap<String, Job>()

    /** Subtitles handed over with a picked source, used when its download starts. */
    private val pendingSubtitles = ConcurrentHashMap<String, List<SubtitleFile>>()

    private val _entries = MutableStateFlow(
        // Anything that was running when the app closed is paused, the user resumes it
        followMovedFolder(file.read()).map {
            if (it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued) {
                it.copy(status = DownloadStatus.Paused, speed = 0)
            } else it
        }.toPersistentList()
    )
    val entries: StateFlow<PersistentList<DownloadEntry>> = _entries.asStateFlow()

    /** The saved list, with files from the old CloudStream folder found where the platform moved them. */
    private fun followMovedFolder(list: List<DownloadEntry>): List<DownloadEntry> {
        // With a folder of the user's own the old one stays, as theirs may be inside it. Going back to
        // the default then uses the old one until the next start moves it
        val ownFolder = SettingsStore.state.value.downloadFolder != null
        val downloads = com.lagradost.cloudstream4.desktop.Platform.defaultDownloadFolder(moveOld = !ownFolder)
        val moved = list.map { e ->
            e.copy(filePath = e.filePath?.let { inMovedFolder(it, downloads) }, subtitles = e.subtitles.map { inMovedFolder(it, downloads) })
        }
        if (moved != list) runCatching { file.write(moved) }.onFailure { System.err.println("Could not save moved downloads: $it") }
        return moved
    }

    /** [path] as it is now that the CloudStream folder became [downloads]. Unchanged if it still exists, or isn't there either. */
    internal fun inMovedFolder(path: String, downloads: File): String {
        if (File(path).exists()) return path
        val inside = path.substringAfterLast("${File.separator}CloudStream${File.separator}", "").ifEmpty { return path }
        val moved = File(downloads, inside)
        return if (moved.exists()) moved.path else path
    }

    fun idFor(apiName: String, episodeData: String): String =
        UUID.nameUUIDFromBytes("$apiName|$episodeData".toByteArray()).toString()

    fun entry(apiName: String, episodeData: String): DownloadEntry? =
        _entries.value.firstOrNull { it.id == idFor(apiName, episodeData) }

    /** The downloaded file for an episode, if it finished and still exists on disk. */
    fun completedFile(apiName: String, episodeData: String): DownloadEntry? =
        entry(apiName, episodeData)?.takeIf { it.status == DownloadStatus.Completed && it.file?.exists() == true }

    val folder: File
        get() = File(
            SettingsStore.state.value.downloadFolder
                ?: com.lagradost.cloudstream4.desktop.Platform.defaultDownloadFolder().path
        ).apply { mkdirs() }

    // ---------- Commands ----------

    fun enqueue(request: DownloadRequest) {
        val id = idFor(request.apiName, request.episode.data)
        if (request.subtitles.isNotEmpty()) pendingSubtitles[id] = request.subtitles
        val existing = _entries.value.firstOrNull { it.id == id }
        if (existing != null) {
            if (existing.status == DownloadStatus.Completed) return
            // A different source was picked: start over with it. The old worker is stopped first and
            // its partial file removed, or the new source would carry on from the old one's bytes
            if (request.link != null && request.link.url != existing.link?.url) {
                val switch = {
                    discardPartial(id)
                    set(id) {
                        // Stopped mid-download: back in line, so the queue starts it again
                        val status = if (it.status == DownloadStatus.Downloading) DownloadStatus.Queued else it.status
                        it.copy(link = request.link, chosen = true, status = status, error = null)
                    }
                    resume(id)
                }
                val old = jobs[id]
                if (old == null || old.isCompleted) switch()
                else {
                    // Stays listed until it has stopped, so no second worker starts on the same file
                    old.cancel()
                    scope.launch {
                        old.join()
                        switch()
                    }
                }
                return
            }
            resume(id)
            return
        }
        val entry = DownloadEntry(
            id = id,
            apiName = request.apiName,
            parentUrl = request.parentUrl,
            title = request.title,
            posterUrl = request.posterUrl,
            posterHeaders = request.posterHeaders,
            episodeData = request.episode.data,
            episodeName = request.episode.name,
            season = request.episode.season,
            episode = request.episode.episode,
            status = DownloadStatus.Queued,
            link = request.link,
            chosen = request.link != null,
            maxQuality = request.maxQuality,
            profile = com.lagradost.cloudstream4.desktop.data.Profiles.current.takeIf { it.kids }?.id,
        )
        _entries.update { (it + entry).toPersistentList() }
        save()
        pump()
    }

    fun pause(id: String) {
        // The job stays listed until it has really stopped (a blocking read can take a while), so
        // a quick resume waits for it instead of starting a second worker on the same file
        jobs[id]?.cancel()
        set(id) { if (it.status == DownloadStatus.Completed) it else it.copy(status = DownloadStatus.Paused, speed = 0) }
        save()
        pump()
    }

    fun resume(id: String) {
        set(id) {
            if (it.status == DownloadStatus.Completed || it.status == DownloadStatus.Downloading) it
            else it.copy(status = DownloadStatus.Queued, error = null)
        }
        save()
        pump()
    }

    internal fun setWatched(id: String) {
        set(id) { it.copy(watched = true) }
        save()
    }

    @Volatile private var metered = false
    private val _waitingForWifi = MutableStateFlow(false)
    /** Downloads are held back until the connection isn't mobile data. */
    val waitingForWifi: StateFlow<Boolean> = _waitingForWifi.asStateFlow()

    /** Android: whether the connection is mobile data, each time it changes. */
    fun networkChanged(metered: Boolean) {
        this.metered = metered
        wifiOnlyChanged()
    }

    /** Call after the Wi-Fi only setting changes too. */
    fun wifiOnlyChanged() {
        val wait = metered && SettingsStore.state.value.downloadOnWifiOnly
        if (!_waitingForWifi.compareAndSet(!wait, wait)) return
        if (wait) {
            // Back in line, to carry on by themselves
            _entries.value.filter { it.status == DownloadStatus.Downloading }.forEach { e ->
                jobs[e.id]?.cancel()
                set(e.id) { if (it.status == DownloadStatus.Downloading) it.copy(status = DownloadStatus.Queued, speed = 0) else it }
            }
            save()
        } else {
            pump()
        }
    }

    /** Call after the parallel limit changes: starts more if it went up. Running ones are never stopped. */
    fun limitChanged() = pump()

    /** 1-based place in line for a waiting download, in the order they will start. Null when not waiting. */
    fun queuePosition(id: String): Int? {
        val waiting = _entries.value.filter { it.status == DownloadStatus.Queued }.sortedBy { it.addedAt }
        return waiting.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.plus(1)
    }

    /** Pauses every unfinished download of one title. */
    fun pauseAll(apiName: String, parentUrl: String) {
        _entries.value.filter { it.apiName == apiName && it.parentUrl == parentUrl }
            .filter { it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading }
            .forEach { pause(it.id) }
    }

    /** Whether anything is downloading or waiting to. */
    val anyActive: Boolean
        get() = !_waitingForWifi.value && _entries.value.any { it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading }

    /** Pauses everything that's downloading or waiting, such as before quitting. */
    fun pauseEverything() {
        _entries.value.filter { it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading }.forEach { pause(it.id) }
    }

    /** Resumes or retries every unfinished download of one title. */
    fun resumeAll(apiName: String, parentUrl: String) {
        _entries.value.filter { it.apiName == apiName && it.parentUrl == parentUrl }
            .filter { it.status == DownloadStatus.Paused || it.status == DownloadStatus.Failed }
            .forEach { resume(it.id) }
    }

    /** Cancels and removes the download, deleting its files. */
    fun delete(id: String) {
        val job = jobs[id]?.apply { cancel() }
        val entry = _entries.value.firstOrNull { it.id == id } ?: return
        _entries.update { list -> list.filterNot { it.id == id }.toPersistentList() }
        save()
        fun removeFiles() {
            if (entry.isPackage) entry.file?.parentFile?.deleteRecursively() else entry.file?.delete()
            entry.file?.let { File(it.path + ".part").delete() }
            entry.subtitles.forEach { File(it).delete() }
            // Remove the season's and the title's folders once they are empty
            removeEmptyTitleFolder(entry.file?.parentFile?.let { if (entry.isPackage) it.parentFile else it }, entry)
        }
        // A running download's files go once it has stopped writing to them, or it could make them again
        if (job == null || job.isCompleted) {
            removeFiles()
            pump()
        } else {
            scope.launch {
                job.join()
                removeFiles()
                pump()
            }
        }
    }

    /**
     * Moves finished downloads to [destination], keeping each title's own folder and subtitles.
     * Incomplete downloads are left where they are, since resuming depends on their path.
     */
    suspend fun move(ids: Collection<String>, destination: File): MoveResult = withContext(Dispatchers.IO) {
        val selected = _entries.value.filter { it.id in ids }
        val finished = selected.filter { it.status == DownloadStatus.Completed }
        val skipped = selected.size - finished.size
        if (finished.isEmpty()) return@withContext MoveResult(0, skipped, 0)
        if (!destination.isDirectory && !destination.mkdirs()) {
            return@withContext MoveResult(0, skipped, finished.size)
        }
        if (!destination.canWrite()) return@withContext MoveResult(0, skipped, finished.size)

        var moved = 0
        var failed = 0
        for (entry in finished) {
            val updated = runCatching { moveEntry(entry, destination) }.getOrNull()
            if (updated == null) {
                failed++
                continue
            }
            moved++
            // Saved after each one: if the app is closed during a long move, those already moved
            // aren't left pointing at their old place
            _entries.update { list -> list.map { if (it.id == updated.id) updated else it }.toPersistentList() }
            save()
        }
        MoveResult(moved, skipped, failed)
    }

    private fun moveEntry(entry: DownloadEntry, destination: File): DownloadEntry? {
        val file = entry.file ?: return null
        if (!file.exists()) return null
        val titleDir = titleDir(destination, entry).apply { mkdirs() }

        if (entry.isPackage) {
            val sourceFolder = file.parentFile ?: return null
            val targetFolder = uniqueTarget(sourceFolder, titleDir)
            if (!movePath(sourceFolder, targetFolder)) return null
            val newFile = File(targetFolder, file.name)
            val subtitles = moveSubtitles(entry.subtitles, titleDir)
            removeEmptyTitleFolder(sourceFolder.parentFile, entry)
            return entry.copy(filePath = newFile.path, subtitles = subtitles)
        }

        val target = uniqueTarget(file, titleDir)
        if (!movePath(file, target)) return null
        val subtitles = moveSubtitles(entry.subtitles, titleDir)
        removeEmptyTitleFolder(file.parentFile, entry)
        return entry.copy(filePath = target.path, subtitles = subtitles)
    }

    /** [target] itself when it is already the source, otherwise a free name in [dir]. */
    private fun uniqueTarget(source: File, dir: File): File {
        val direct = File(dir, source.name)
        if (direct.absoluteFile.normalize() == source.absoluteFile.normalize()) return source
        if (!direct.exists()) return direct
        val directory = source.isDirectory
        // Keep a package's ".hls" ending, which is how a split-track download is recognised
        val hlsFolder = directory && source.extension.equals("hls", ignoreCase = true)
        val base = if (directory && !hlsFolder) source.name else source.nameWithoutExtension
        val extension = when {
            hlsFolder -> ".hls"
            directory -> ""
            else -> source.extension.takeIf { it.isNotBlank() }?.let { ".$it" }.orEmpty()
        }
        var n = 2
        while (true) {
            val candidate = File(dir, if (extension.isEmpty()) "$base ($n)" else "$base ($n)$extension")
            if (!candidate.exists()) return candidate
            n++
        }
    }

    /** Moves one file or folder, copying first when the destination is on another volume. */
    private fun movePath(source: File, target: File): Boolean {
        if (source.absoluteFile.normalize() == target.absoluteFile.normalize()) return true
        target.parentFile?.mkdirs()
        if (source.renameTo(target)) return true
        // Different volumes: copy first, then remove the source
        return try {
            if (source.isDirectory) source.copyRecursively(target, overwrite = false)
            else source.copyTo(target, overwrite = false)
            if (!target.exists()) return false
            // The copy is complete, so the move is done: removing the original is a best effort. A
            // delete that fails partway must not leave the download pointing at what's left of it
            if (!source.deleteRecursively()) System.err.println("Moved, but couldn't remove all of ${source.path}")
            true
        } catch (t: Throwable) {
            // Leave no half-copied file or folder behind
            target.deleteRecursively()
            false
        }
    }

    private fun moveSubtitles(subtitles: List<String>, titleDir: File): List<String> =
        subtitles.map { path ->
            val source = File(path)
            if (!source.exists()) return@map path
            val target = uniqueTarget(source, titleDir)
            if (movePath(source, target)) target.path else path
        }

    /**
     * Removes [entry]'s season folder once it's empty, then its title's. Only folders this app named
     * so: the download may have been moved to any folder, which stays even when nothing is left in it.
     */
    private fun removeEmptyTitleFolder(dir: File?, entry: DownloadEntry) {
        val root = folder.absoluteFile.normalize()
        val title = safeName(entry.title)
        var at = dir?.absoluteFile?.normalize() ?: return
        if (entry.season != null && at.name == "Season ${entry.season}" && at.parentFile?.name == title) {
            if (at.listFiles()?.isEmpty() != true || !at.delete()) return
            at = at.parentFile
        }
        if (at != root && at.name == title && at.listFiles()?.isEmpty() == true) at.delete()
    }

    /** "Title/Season 3" for an episode with a season, otherwise "Title", inside [root]. */
    private fun titleDir(root: File, entry: DownloadEntry): File {
        val title = File(root, safeName(entry.title))
        return entry.season?.let { File(title, "Season $it") } ?: title
    }

    /** Starts queued downloads up to the parallel limit, oldest first. */
    @Synchronized
    private fun pump() {
        // Completed, not just cancelled: a cancelled download may still be finishing a write
        jobs.entries.removeIf { it.value.isCompleted }
        if (_waitingForWifi.value) return
        val free = maxParallel - jobs.size
        if (free <= 0) return
        _entries.value
            .filter { it.status == DownloadStatus.Queued && !jobs.containsKey(it.id) }
            .sortedBy { it.addedAt }
            .take(free)
            .forEach { entry ->
                set(entry.id) { it.copy(status = DownloadStatus.Downloading, error = null) }
                jobs[entry.id] = scope.launch { work(entry.id) }
            }
    }

    // ---------- Worker ----------

    private suspend fun work(id: String) {
        val me = kotlinx.coroutines.currentCoroutineContext()[Job]
        try {
            val entry = current(id) ?: return
            val chosen = entry.link?.takeIf { entry.chosen }
            val succeeded = if (chosen != null) {
                // The user picked this source, so use only it
                pendingSubtitles.remove(id)?.let { downloadSubtitles(id, it) }
                try {
                    tryLinks(id, listOf(chosen))
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    throw IOException("${t.message ?: "Download failed"} Try another source.", t)
                }
            } else {
                val link = entry.link?.let { listOf(it) }?.takeIf { entry.bytesDone > 0 || entry.segmentsDone > 0 }
                // Try the saved link first when resuming, then freshly loaded links
                link?.let { tryLinks(id, it) } == true || run {
                    val (links, subs) = findLinks(entry.apiName, entry.episodeData, maxQuality = entry.maxQuality)
                    if (links.isEmpty()) throw IOException("No downloadable links were found. Streams in DASH or torrent form can't be downloaded.")
                    downloadSubtitles(id, subs)
                    tryLinks(id, links)
                }
            }
            if (!succeeded) throw IOException("None of the sources could be downloaded.")
            set(id) { it.copy(status = DownloadStatus.Completed, speed = 0, error = null) }
            current(id)?.let { done -> scope.launch { saveSkipTimes(done) } }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            set(id) { it.copy(status = DownloadStatus.Failed, speed = 0, error = t.message ?: t.javaClass.simpleName) }
        } finally {
            save()
            // Only this worker's own entry: a newer one for the same download may be listed by now
            jobs.remove(id, me)
            pump()
        }
    }

    /** Looks up the episode's skip times while online, so its skip buttons show when it plays offline. */
    private suspend fun saveSkipTimes(entry: DownloadEntry) {
        if (!SettingsStore.state.value.skipButtons) return
        runCatching {
            val show = providerByName(entry.apiName)?.load(entry.parentUrl) ?: return
            // The video's length is filled in when it plays
            SkipStamps.find(show, entry.playable, durationMs = 0, hasNextEpisode = false)
        }
    }

    /**
     * Asks the extension for links and keeps the downloadable ones (direct files and HLS), best
     * first. [onUpdate] gets the list so far each time a link arrives, so a picker can fill in live.
     */
    suspend fun findLinks(
        apiName: String,
        episodeData: String,
        maxQuality: Int? = null,
        onUpdate: (List<SavedLink>, List<SubtitleFile>) -> Unit = { _, _ -> },
    ): Pair<List<SavedLink>, List<SubtitleFile>> {
        val api = providerByName(apiName) ?: throw IOException("The $apiName extension isn't loaded.")
        val links = mutableListOf<ExtractorLink>()
        val subs = mutableListOf<SubtitleFile>()
        // -1 asks for the best, null follows the Settings preference
        val preferred = when (maxQuality) {
            null -> SettingsStore.state.value.preferredQuality
            -1 -> null
            else -> maxQuality
        }
        fun usable(done: Boolean = false): List<SavedLink> = synchronized(links) { links.toList() }
            .filter { it.type == ExtractorLinkType.VIDEO || it.type == ExtractorLinkType.M3U8 }
            .distinctBy { it.url }
            // Only the qualities chosen in Settings, unless this download asks for its own
            .let { if (maxQuality == null) SourcePreferences.split(it, done).first else it }
            .sortedWith(
                compareBy<ExtractorLink> { if (preferred != null && it.quality > preferred) 1 else 0 }
                    .thenByDescending { it.quality }
                    // Direct files are simpler and faster than segmented streams
                    .thenBy { if (it.type == ExtractorLinkType.VIDEO) 0 else 1 }
            )
            .map { SavedLink(it.source, it.name, it.url, it.referer, it.quality, it.headers, it.type) }
        fun subtitles() = synchronized(subs) { subs.distinctBy { it.url } }

        withTimeoutOrNull(90_000) {
            searchSources(
                api,
                episodeData,
                { sub -> synchronized(subs) { subs += sub }; onUpdate(usable(), subtitles()) },
                { link -> synchronized(links) { links += link }; onUpdate(usable(), subtitles()) },
            ).onFailure { e ->
                // What was found before it failed is still good. An extension's own time limit isn't
                // this download being cancelled, so it's reported like any other error
                if (synchronized(links) { links.isEmpty() }) throw if (e is CancellationException) IOException(e.userMessage(), e) else e
            }
        }
        return usable(done = true) to subtitles()
    }

    /**
     * Tries each link in turn. Returns true once one downloads completely.
     *
     * The entry's link always names the source its partial file came from: the downloaders only
     * resume when that is the link they were given. So before another source starts, what the
     * previous one left is removed, or the new source's bytes would be added onto the old one's.
     * A failed link keeps its partial file and progress, so trying the same link again resumes.
     */
    private suspend fun tryLinks(id: String, links: List<SavedLink>): Boolean {
        var lastError: Throwable? = null
        for (link in links) {
            coroutineScope { ensureActive() }
            if (current(id)?.link?.url != link.url) discardPartial(id)
            set(id) { it.copy(link = link, error = null) }
            try {
                if (link.type == ExtractorLinkType.M3U8) downloadHls(id, link) else downloadDirect(id, link)
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastError = t
            }
        }
        lastError?.let { throw it }
        return false
    }

    /** Deletes what an unfinished download left on disk and forgets its progress. */
    private fun discardPartial(id: String) {
        val entry = current(id) ?: return
        if (entry.status != DownloadStatus.Completed) {
            entry.file?.let { f ->
                when {
                    HlsPackage.isPackage(f) -> f.parentFile?.deleteRecursively()
                    f.name.endsWith(".part") -> f.delete()
                }
            }
        }
        set(id) { it.copy(bytesDone = 0, segmentsDone = 0, segmentsTotal = null, bytesTotal = null, chunkSize = null, doneChunks = emptyList()) }
    }

    /** fMP4 streams keep their codec setup in a separate init segment; without it nothing plays. */
    private suspend fun fetchInitSegment(items: M3u8Helper2.LazyHlsDownloadData): ByteArray? {
        val url = items.initSegmentUrl ?: return null
        var last: Throwable? = null
        for (attempt in 0 until 3) {
            try {
                val body = app.get(url, headers = items.headers, verify = false).body
                return body.bytes().also { body.close() }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                last = t
                if (attempt < 2) delay(1_500)
            }
        }
        throw IOException("The stream's initialization segment failed to download.", last)
    }

    private fun File.startsWith(bytes: ByteArray): Boolean {
        if (!exists() || length() < bytes.size) return false
        val head = ByteArray(bytes.size)
        RandomAccessFile(this, "r").use { it.readFully(head) }
        return head.contentEquals(bytes)
    }

    private fun headersFor(link: SavedLink): Map<String, String> = buildMap {
        put("User-Agent", USER_AGENT)
        if (link.referer.isNotBlank()) put("Referer", link.referer)
        link.headers.forEach { (k, v) ->
            keys.firstOrNull { it.equals(k, ignoreCase = true) }?.let { remove(it) }
            put(k, v)
        }
    }

    private fun targetBase(entry: DownloadEntry): File {
        // A download already under way carries on in the folder it started in, even after the
        // download folder changed, or it would start again from nothing
        val startedFile = entry.file
            ?.takeIf { entry.status != DownloadStatus.Completed && (entry.bytesDone > 0 || entry.segmentsDone > 0) }
        val started = startedFile
            ?.let { if (it.name == HlsPackage.MASTER) it.parentFile?.parentFile else it.parentFile }
            ?.takeIf { it.isDirectory }
        // And under the name it started with, which may have been told apart from another's
        if (started != null) startedName(startedFile)?.let { return File(started, it) }
        val dir = started ?: titleDir(folder, entry).apply { mkdirs() }
        val name = fileName(entry)
        // Another download whose name comes out the same (two titles called the same, the same
        // episode from two extensions, specials with no numbers) would share its partial file and
        // replace its finished one. The one added first keeps the plain name
        val natural = File(dir, name).path
        val rivals = _entries.value.filter { other ->
            other.id != entry.id &&
                (other.addedAt < entry.addedAt || (other.addedAt == entry.addedAt && other.id < entry.id)) &&
                // Ignoring case: macOS and Windows disks do, so "Show" and "show" are one file there
                naturalBase(other).path.equals(natural, ignoreCase = true)
        }
        val unique = when {
            rivals.isEmpty() -> name
            rivals.none { it.apiName == entry.apiName } -> safeName("$name (${entry.apiName})")
            else -> safeName("$name [${entry.id.take(8)}]")
        }
        return File(dir, unique)
    }

    /** The base name a partial download was saved under: "Name.mp4.part", "Name.hls.part" or "Name.hls/master.m3u8". */
    private fun startedName(file: File): String? = when {
        file.name == HlsPackage.MASTER -> file.parentFile?.name?.removeSuffix(".hls")
        file.name.endsWith(".part") -> file.name.removeSuffix(".part").substringBeforeLast('.', "")
        else -> null
    }?.takeIf { it.isNotBlank() }

    private fun fileName(entry: DownloadEntry): String = safeName(
        when {
            entry.season != null && entry.episode != null ->
                "S%02dE%02d".format(entry.season, entry.episode) + (entry.episodeName?.let { " - $it" } ?: "")
            entry.episode != null -> "E%02d".format(entry.episode) + (entry.episodeName?.let { " - $it" } ?: "")
            entry.episodeName != null -> entry.episodeName
            else -> entry.title
        }
    )

    /** Where [entry]'s files go before telling it apart from other downloads with the same name. */
    private fun naturalBase(entry: DownloadEntry): File {
        val dir = entry.file
            ?.let { if (it.name == HlsPackage.MASTER) it.parentFile?.parentFile else it.parentFile }
            ?: titleDir(folder, entry)
        return File(dir, fileName(entry))
    }

    /**
     * A title or episode name as a file or folder name on any system: no separators or characters
     * Windows refuses, never "." or ".." (which would name the folder above), no leading dot
     * (hidden), no trailing dot or space (Windows drops them), and no device name like "CON".
     */
    internal fun safeName(name: String): String {
        val cleaned = name.replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim()
            .take(120).trimStart('.', ' ').trimEnd('.', ' ')
            .ifBlank { "Untitled" }
        // Names Windows keeps for devices: a folder or file called that (any extension) can't be made
        val reserved = cleaned.substringBefore('.').trim().uppercase().let {
            it in setOf("CON", "PRN", "AUX", "NUL") || Regex("(COM|LPT)[1-9]").matches(it)
        }
        return if (reserved) "_$cleaned" else cleaned
    }

    /**
     * Separate HTTP/1.1 connections for downloads. Over HTTP/2 every range request would share a
     * single connection, and per-connection speed limits are what multiple connections get around.
     */
    private val downloadClient by lazy {
        app.baseClient.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(32, 5, TimeUnit.MINUTES))
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private suspend fun downloadDirect(id: String, link: SavedLink) {
        val entry = current(id) ?: return
        // The url often has no extension, the release name in the link usually does (".mkv")
        val ext = extensionFrom(link.url)
            ?: parseSourceInfo(link.name, link.source, link.quality, link.type).format?.lowercase()?.takeIf { it.length in 2..4 }
            ?: "mp4"
        val target = File(targetBase(entry).path + ".$ext")
        val part = File(target.path + ".part")
        val headers = headersFor(link)
        val wanted = SettingsStore.state.value.downloadConnections

        if (wanted > 1) {
            val probe = runCatching { SegmentedDownload.probe(downloadClient, link.url, headers) }.getOrNull()
            if (probe?.contentType?.startsWith("text/html") == true) {
                throw IOException("The host returned a web page instead of the video.")
            }
            val total = probe?.total
            if (probe != null && probe.acceptsRanges && total != null && total > 16L shl 20) {
                val resume = entry.chunkSize != null && entry.bytesTotal == total && entry.link?.url == link.url &&
                    part.exists() && part.length() == total
                val chunkSize = if (resume) entry.chunkSize!! else SegmentedDownload.chunkSizeFor(total)
                // A partial file from a single-connection download is complete from its start,
                // so the chunks it fully covers are already done
                val singlePrefix = !resume && entry.chunkSize == null && entry.link?.url == link.url &&
                    part.exists() && part.length() in 1 until total
                val alreadyDone = when {
                    resume -> entry.doneChunks
                    singlePrefix -> (0 until (part.length() / chunkSize).toInt()).toList()
                    else -> emptyList()
                }
                if (!resume && !singlePrefix) part.delete()
                val segmented = SegmentedDownload(downloadClient, link.url, headers, part, total, chunkSize, wanted, alreadyDone)
                set(id) {
                    it.copy(filePath = part.path, bytesTotal = total, chunkSize = chunkSize, doneChunks = segmented.doneChunks, bytesDone = segmented.bytesDone)
                }
                try {
                    coroutineScope {
                        val ticker = launch {
                            val meter = SpeedMeter(segmented.bytesDone)
                            while (isActive) {
                                delay(1_000)
                                val bytes = segmented.bytesDone
                                val speed = meter.tick(bytes)
                                set(id) {
                                    it.copy(bytesDone = bytes, doneChunks = segmented.doneChunks, connections = segmented.activeConnections, speed = speed ?: it.speed)
                                }
                                save()
                            }
                        }
                        try {
                            segmented.run()
                        } finally {
                            ticker.cancel()
                        }
                    }
                } catch (e: RangesNotSupported) {
                    // The host stopped honouring ranges part way, start again in one piece
                    part.delete()
                    set(id) { it.copy(bytesDone = 0, chunkSize = null, doneChunks = emptyList(), connections = 0) }
                    downloadSingle(id, link, target, part)
                    return
                } finally {
                    set(id) { it.copy(bytesDone = segmented.bytesDone, doneChunks = segmented.doneChunks, connections = 0) }
                }
                finish(id, part, target)
                return
            }
        }
        downloadSingle(id, link, target, part)
    }

    /** One connection, for hosts that don't support ranges. Resumes by appending. */
    private suspend fun downloadSingle(id: String, link: SavedLink, target: File, part: File) {
        val entry = current(id) ?: return
        // A partial file from a multi-connection attempt has holes, so it can't be appended to
        val offset = if (entry.link?.url == link.url && entry.chunkSize == null && part.exists()) part.length() else 0L
        if (offset == 0L) part.delete()

        val request = Request.Builder().url(link.url).apply {
            headersFor(link).forEach { (k, v) -> header(k, v) }
            if (offset > 0) header("Range", "bytes=$offset-")
        }.build()

        downloadClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The host answered with HTTP ${response.code}.")
            val type = response.header("Content-Type").orEmpty()
            if (type.startsWith("text/html")) throw IOException("The host returned a web page instead of the video.")
            val resuming = offset > 0 && response.code == 206
            val start = if (resuming) offset else 0L
            val total = response.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                ?: response.body.contentLength().takeIf { it > 0 }?.plus(start)
            // Written from its start in one piece now, so no longer a multi-connection file
            set(id) { it.copy(filePath = part.path, bytesDone = start, bytesTotal = total, connections = 1, chunkSize = null, doneChunks = emptyList()) }

            FileOutputStream(part, resuming).use { out ->
                response.body.byteStream().use { input ->
                    val buffer = ByteArray(256 * 1024)
                    var done = start
                    val meter = SpeedMeter(start)
                    while (true) {
                        coroutineScope { ensureActive() }
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        done += read
                        meter.tick(done)?.let { speed -> set(id) { it.copy(bytesDone = done, speed = speed) }; save() }
                    }
                    set(id) { it.copy(bytesDone = done, bytesTotal = total ?: done, connections = 0) }
                }
            }
        }
        finish(id, part, target)
    }

    private suspend fun downloadHls(id: String, link: SavedLink) {
        val entry = current(id) ?: return
        val stream = M3u8Helper.M3u8Stream(link.url, link.quality, headersFor(link))
        val items = try {
            M3u8Helper2.hslLazy(stream, selectBest = true, requireAudio = true)
        } catch (e: IllegalStateException) {
            // Audio in its own playlist: download both tracks and save them as a local HLS package
            if (e.message?.contains("no video with audio") != true) throw e
            downloadHlsSeparateAudio(id, link)
            return
        }
        val base = targetBase(entry)
        // Extension is decided at the end from the data, "ts" or "mp4"
        val part = File(base.path + ".hls.part")
        val init = fetchInitSegment(items)

        val sameLink = entry.link?.url == link.url && part.exists() && entry.segmentsTotal == items.size
        var index = if (sameLink) entry.segmentsDone else 0
        var written = if (sameLink) entry.bytesDone else 0L
        RandomAccessFile(part, "rw").use { it.setLength(written) }
        if (init != null && !part.startsWith(init)) {
            // Older partial downloads started with the first media segment. Keep those bytes and
            // put the init segment in front instead of downloading them again.
            if (part.length() > 0) {
                val media = part.readBytes()
                part.writeBytes(init + media)
                written += init.size
            } else {
                part.writeBytes(init)
                written = init.size.toLong()
                index = 0
            }
        }
        set(id) { it.copy(filePath = part.path, segmentsTotal = items.size, segmentsDone = index, bytesDone = written) }

        FileOutputStream(part, true).use { out ->
            val meter = SpeedMeter(written)
            while (index < items.size) {
                coroutineScope { ensureActive() }
                val window = (index until minOf(index + PARALLEL_SEGMENTS, items.size)).toList()
                val chunks = coroutineScope {
                    window.map { i -> async { items.resolveLinkSafe(i) } }.awaitAll()
                }
                for (chunk in chunks) {
                    if (chunk == null) throw IOException("Segment ${index + 1} of ${items.size} failed to download.")
                    out.write(chunk)
                    written += chunk.size
                    index++
                }
                out.flush()
                val done = index
                val bytes = written
                val speed = meter.tick(bytes)
                set(id) { it.copy(segmentsDone = done, bytesDone = bytes, speed = speed ?: it.speed) }
                if (speed != null) save()
            }
        }
        // MPEG-TS packets start with the sync byte 0x47, anything else is fragmented mp4
        val firstByte = part.inputStream().use { it.read() }
        val target = File(base.path + if (firstByte == 0x47) ".ts" else ".mp4")
        finish(id, part, target)
    }

    /**
     * For streams that keep their audio in a separate playlist: the best video variant and its
     * default audio are downloaded side by side into a folder that plays offline as HLS.
     * Subtitles listed in the playlist are saved next to it too.
     */
    private suspend fun downloadHlsSeparateAudio(id: String, link: SavedLink) {
        val entry = current(id) ?: return
        val headers = headersFor(link)
        val text = app.get(link.url, headers = headers, verify = false).text
        val master = HlsPlaylistParser.parse(link.url, text) ?: throw IOException("The stream's playlist couldn't be read.")
        val variant = master.variants.filter { !it.isTrickPlay() }
            .maxByOrNull { (it.format.width * it.format.height).toLong() * 1000L + it.format.averageBitrate.toLong() }
            ?: throw IOException("The stream has no video.")
        val group = master.audios.filter { it.groupId == variant.audioGroupId && it.url != null }
        val audio = group.firstOrNull { it.format.selectionFlags and 1 != 0 } ?: group.firstOrNull()
            ?: throw IOException("The stream's audio couldn't be found.")

        val video = M3u8Helper2.hslLazy(M3u8Helper.M3u8Stream(variant.url.toString(), variant.format.height.takeIf { it > 0 }, headers), selectBest = true, requireAudio = false)
        val sound = M3u8Helper2.hslLazy(M3u8Helper.M3u8Stream(audio.url.toString(), null, headers), selectBest = true, requireAudio = false)
        val videoInit = fetchInitSegment(video)
        val audioInit = fetchInitSegment(sound)

        val base = targetBase(entry)
        val dir = HlsPackage.folderFor(base)
        val total = video.size + sound.size
        // A different source or segment count means the old folder belongs to another stream
        if (!(entry.link?.url == link.url && entry.segmentsTotal == total)) dir.deleteRecursively()
        dir.mkdirs()
        val videoTrack = HlsTrack(dir, "video").apply { load() }
        val audioTrack = HlsTrack(dir, "audio").apply { load() }
        videoInit?.let { videoTrack.saveInit(it) }
        audioInit?.let { audioTrack.saveInit(it) }
        set(id) { it.copy(filePath = File(dir, HlsPackage.MASTER).path, segmentsTotal = total) }

        val meter = SpeedMeter(videoTrack.bytes + audioTrack.bytes)
        suspend fun fetch(items: M3u8Helper2.LazyHlsDownloadData, track: HlsTrack, label: String) {
            while (track.segments.size < items.size) {
                coroutineScope { ensureActive() }
                val start = track.segments.size
                val window = (start until minOf(start + PARALLEL_SEGMENTS, items.size)).toList()
                val chunks = coroutineScope { window.map { i -> async { items.resolveLinkSafe(i) } }.awaitAll() }
                chunks.forEachIndexed { k, chunk ->
                    val i = window[k]
                    if (chunk == null) throw IOException("$label segment ${i + 1} of ${items.size} failed to download.")
                    track.append(chunk, items.allTsLinks[i].time ?: 10.0)
                }
                val done = videoTrack.segments.size + audioTrack.segments.size
                val bytes = videoTrack.bytes + audioTrack.bytes
                val speed = meter.tick(bytes)
                set(id) { it.copy(segmentsDone = done, bytesDone = bytes, speed = speed ?: it.speed) }
                if (speed != null) save()
            }
        }
        fetch(video, videoTrack, "Video")
        fetch(sound, audioTrack, "Audio")

        HlsPackage.writeMaster(
            dir, videoTrack, audioTrack,
            audioName = audio.name.ifBlank { audio.format.label ?: "Audio" },
            audioLanguage = audio.format.language,
            width = variant.format.width.takeIf { it > 0 },
            height = variant.format.height.takeIf { it > 0 },
        )
        saveHlsSubtitles(id, master, variant.subtitleGroupId, headers, base)
        set(id) { it.copy(filePath = File(dir, HlsPackage.MASTER).path) }
    }

    /** Subtitles the playlist lists as a single file each (usually WebVTT), saved like provider subtitles. */
    private suspend fun saveHlsSubtitles(
        id: String,
        master: HlsPlaylistParser.HlsMultivariantPlaylist,
        groupId: String?,
        headers: Map<String, String>,
        base: File,
    ) {
        val renditions = master.subtitles.filter { it.url != null && (groupId == null || it.groupId == groupId) }.take(12)
        val saved = renditions.mapNotNull { r ->
            runCatching {
                val playlistUrl = r.url.toString()
                val playlist = app.get(playlistUrl, headers = headers, verify = false).text
                val files = playlist.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                // Segmented subtitles would need joining; most sites list one file
                val only = files.singleOrNull() ?: return@runCatching null
                val url = java.net.URI(playlistUrl).resolve(only).toString()
                val lang = safeName(r.name.ifBlank { r.format.language ?: "Subtitles" }).take(30)
                val ext = extensionFrom(url)?.takeIf { it in setOf("srt", "vtt", "ass", "ssa") } ?: "vtt"
                val file = File("${base.path}.$lang.$ext")
                file.writeBytes(app.get(url, headers = headers, verify = false).body.bytes())
                file.path
            }.getOrNull()
        }
        if (saved.isNotEmpty()) set(id) { it.copy(subtitles = (it.subtitles + saved).distinct()) }
    }

    private fun finish(id: String, part: File, target: File) {
        target.delete()
        if (!part.renameTo(target)) throw IOException("Could not save ${target.name}.")
        set(id) { it.copy(filePath = target.path) }
    }

    private suspend fun downloadSubtitles(id: String, subs: List<SubtitleFile>) {
        val entry = current(id) ?: return
        val base = targetBase(entry)
        val saved = subs.take(12).mapIndexedNotNull { i, sub ->
            runCatching {
                val ext = extensionFrom(sub.url)?.takeIf { it in setOf("srt", "vtt", "ass", "ssa", "sub") } ?: "vtt"
                val lang = safeName(sub.lang).take(30)
                val file = File("${base.path}.${if (i == 0) lang else "$lang-$i"}.$ext")
                val request = Request.Builder().url(sub.url).apply {
                    header("User-Agent", USER_AGENT)
                    sub.headers?.forEach { (k, v) -> header(k, v) }
                }.build()
                app.baseClient.newCall(request).execute().use { r ->
                    if (!r.isSuccessful) return@runCatching null
                    file.writeBytes(r.body.bytes())
                }
                file.path
            }.getOrNull()
        }
        set(id) { it.copy(subtitles = saved) }
    }

    private fun extensionFrom(url: String): String? =
        runCatching { URI(url).path.substringAfterLast('/', "").substringAfterLast('.', "") }.getOrNull()
            ?.lowercase()?.takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) && it !in setOf("m3u8", "php", "html", "htm") }

    // ---------- State ----------

    private fun current(id: String) = _entries.value.firstOrNull { it.id == id }

    private fun set(id: String, block: (DownloadEntry) -> DownloadEntry) = _entries.update { list ->
        list.map { if (it.id == id) block(it) else it }.toPersistentList()
    }

    @Synchronized
    /**
     * Never throws: a full disk (likely, as downloads fill it) made the worker skip starting the
     * next download, and Pause throw in its click handler. The list stays in memory and the next
     * save writes it.
     */
    private fun save() {
        try {
            file.write(_entries.value)
        } catch (e: Exception) {
            System.err.println("Couldn't save the download list: ${e.message}")
        }
    }

    /** Reports bytes per second at most once a second. */
    private class SpeedMeter(start: Long) {
        private var lastTime = System.currentTimeMillis()
        private var lastBytes = start
        fun tick(bytes: Long): Long? {
            val now = System.currentTimeMillis()
            val elapsed = now - lastTime
            if (elapsed < 1000) return null
            val speed = (bytes - lastBytes) * 1000 / elapsed
            lastTime = now
            lastBytes = bytes
            return speed
        }
    }
}
