package com.lagradost.cloudstream4.desktop.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.lagradost.cloudstream4.desktop.Platform
import java.io.File

/**
 * What the open video has streamed so far, on disk, so going back plays it from here instead of
 * downloading it again: ExoPlayer itself forgets a part once it was played. Emptied when the
 * player closes. In the cache folder, which the system may clear too.
 */
@OptIn(UnstableApi::class)
internal object SeekStore {
    private var cache: SimpleCache? = null
    private var tried = false

    @Synchronized
    private fun open(context: Context): SimpleCache? {
        if (tried) return cache
        tried = true
        cache = runCatching {
            val folder = File(context.cacheDir, "seek").apply { mkdirs() }
            // At most a tenth of the free space, and nothing when the device is nearly full
            val room = minOf(if (Platform.isTv) 512L shl 20 else 1L shl 30, folder.usableSpace / 10)
            if (room < 64L shl 20) return null
            SimpleCache(folder, LeastRecentlyUsedCacheEvictor(room), StandaloneDatabaseProvider(context))
                // Left by a crash, or by the system closing the app
                .also(::empty)
        }.onFailure { StreamLog.log("no seek cache: $it") }.getOrNull()
        return cache
    }

    private fun empty(cache: SimpleCache) = cache.keys.toList().forEach { key -> runCatching { cache.removeResource(key) } }

    /** Forgets everything. Deletes files, so not on the main thread. */
    @Synchronized
    fun clear() {
        cache?.let(::empty)
    }

    /** [upstream], with what it streams kept for going back. */
    fun factory(context: Context, upstream: DataSource.Factory) = DataSource.Factory { Source(context.applicationContext, upstream) }

    /** Picks for each request, once it's known what it is for. */
    private class Source(private val context: Context, private val upstream: DataSource.Factory) : DataSource {
        private val listeners = mutableListOf<TransferListener>()
        private var current: DataSource? = null

        override fun addTransferListener(listener: TransferListener) {
            listeners += listener
        }

        override fun open(spec: DataSpec): Long {
            // ExoPlayer allows gzip for playlists, manifests and keys only: a live one changes, so
            // those always come from the host. Files on the device need no copy either
            val media = !spec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP) && spec.uri.scheme?.startsWith("http", ignoreCase = true) == true
            val cache = if (media) open(context) else null
            val source = if (cache == null) upstream.createDataSource() else CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()
            listeners.forEach(source::addTransferListener)
            current = source
            // No length: an endless live stream, which nobody goes back in
            return source.open(spec.buildUpon().setFlags(spec.flags or DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN).build())
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(current).read(buffer, offset, length)

        override fun getUri(): Uri? = current?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

        override fun close() {
            val source = current
            current = null
            source?.close()
        }
    }
}
