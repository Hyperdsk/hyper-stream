package com.lagradost.cloudstream4.desktop.download

import com.lagradost.cloudstream4.desktop.DesktopToasts
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.plainText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps downloads going with what is watched, when chosen in Settings: once a downloaded episode
 * was watched the next one is downloaded, and the watched one deleted after it's closed. Only ever
 * touches titles the user downloaded something of.
 */
object SmartDownloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The download open in the player, which stays while it is. */
    @Volatile private var playing: String? = null

    internal fun isPlaying(id: String) = playing == id

    /** An episode or film was watched to its end, or close enough. [next] comes after it. */
    fun watched(apiName: String, episodeData: String, next: PlayableEpisode?) {
        val settings = SettingsStore.state.value
        if (!settings.downloadNext && !settings.deleteWatchedDownloads) return
        val entry = DownloadManager.entry(apiName, episodeData)?.takeIf { it.status == DownloadStatus.Completed && it.watched != true } ?: return
        DownloadManager.setWatched(entry.id)
        if (!settings.downloadNext || next == null || DownloadManager.entry(apiName, next.data) != null) return
        // Watched before, such as when an old episode is seen again
        if (LibraryStore.state.value.progress(apiName, next.data)?.finished == true) return
        DownloadManager.enqueue(
            DownloadRequest(entry.apiName, entry.parentUrl, entry.title, entry.posterUrl, entry.posterHeaders, next, maxQuality = entry.maxQuality),
        )
        DesktopToasts.show("Downloading the next episode of ${plainText(entry.title)}")
    }

    /** The player opened this download, or something else, or closed (null). */
    fun nowPlaying(id: String?) {
        playing = id
        if (!SettingsStore.state.value.deleteWatchedDownloads) return
        scope.launch {
            // The player lets go of the file first, and there's time to go back
            delay(5_000)
            cleanUp()
        }
    }

    /** Deletes downloads that were watched since the setting was turned on. */
    internal fun cleanUp() {
        if (!SettingsStore.state.value.deleteWatchedDownloads) return
        val library = LibraryStore.state.value
        DownloadManager.entries.value
            // Started again since: it isn't finished any more
            .filter { it.watched == true && it.id != playing && it.status == DownloadStatus.Completed && library.progress(it.apiName, it.episodeData)?.finished == true }
            .forEach { DownloadManager.delete(it.id) }
    }
}
