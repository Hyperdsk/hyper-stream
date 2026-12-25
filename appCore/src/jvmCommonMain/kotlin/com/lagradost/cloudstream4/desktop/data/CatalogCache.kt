package com.lagradost.cloudstream4.desktop.data

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream4.desktop.meta.CatalogList
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.meta.CatalogSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** The first page of a catalog list, as last read. */
data class SavedList(
    @JsonProperty("titles") val titles: List<CatalogTitle>,
    /** How many the listing gave, for the page after it. */
    @JsonProperty("read") val read: Int,
    @JsonProperty("at") val at: Long,
)

/**
 * Discover's lists on disk: each is asked for twice a day at most, and the last answer still
 * shows when its server is away.
 */
object CatalogCache {
    const val FRESH_MS = 12L * 60 * 60 * 1000

    private class Entry(id: String) {
        val file = jsonFile<Map<String, SavedList>>("catalog/${id.replace(Regex("[^A-Za-z0-9-]"), "_")}.json") { emptyMap() }
        val lock = Mutex()
        @Volatile var saved: SavedList? = null
        @Volatile var read = false
    }

    private val entries = ConcurrentHashMap<String, Entry>()

    private suspend fun entry(id: String): Entry {
        val entry = entries.getOrPut(id) { Entry(id) }
        if (!entry.read) withContext(Dispatchers.IO) {
            if (entry.saved == null) entry.saved = entry.file.read()["list"]
            entry.read = true
        }
        return entry
    }

    /** What was read last, however old. Null when it never was. */
    suspend fun saved(id: String): SavedList? = entry(id).saved

    /** The list's first page: the saved one while it's fresh, or when asking for it fails. */
    suspend fun load(list: CatalogList, now: Long = System.currentTimeMillis()): SavedList {
        val entry = entry(list.id)
        // One question for a list that two rows want
        return entry.lock.withLock {
            entry.saved?.takeIf { now - it.at in 0 until FRESH_MS }?.let { return@withLock it }
            val page = CatalogSources.attempt { list.fetch(0) }.getOrElse { e -> return@withLock entry.saved ?: throw e }
            val new = SavedList(page.titles, page.read, now)
            // Nothing at all is more likely a fault on their side than an empty list
            if (page.titles.isEmpty()) return@withLock entry.saved ?: new
            if (page.complete) {
                entry.saved = new
                entry.file.writeSoon { mapOf("list" to new) }
            }
            new
        }
    }
}
