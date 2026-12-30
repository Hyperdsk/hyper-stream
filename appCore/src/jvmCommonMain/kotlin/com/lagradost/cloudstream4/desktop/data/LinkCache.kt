package com.lagradost.cloudstream4.desktop.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.core.type.TypeReference
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.newAudioFile
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.desktop.player.FreshLinks
import java.io.File
import java.security.MessageDigest

data class CachedLink(
    @JsonProperty("source") val source: String,
    @JsonProperty("name") val name: String,
    @JsonProperty("url") val url: String,
    @JsonProperty("referer") val referer: String,
    @JsonProperty("quality") val quality: Int,
    @JsonProperty("headers") val headers: Map<String, String>,
    @JsonProperty("type") val type: ExtractorLinkType,
    @JsonProperty("extractorData") val extractorData: String? = null,
    /** ClearKey key id and key of an encrypted stream (live channels), which it can't play without. */
    @JsonProperty("kid") val kid: String? = null,
    @JsonProperty("key") val key: String? = null,
    /** The sound, when the video has none of its own (YouTube). Null in lists saved by versions that left it out. */
    @JsonProperty("audio") val audio: List<CachedAudio>? = null,
) {
    @Suppress("DEPRECATION", "DEPRECATION_ERROR")
    suspend fun toLink(): ExtractorLink {
        val link = if (kid != null && key != null) DrmExtractorLink(source, name, url, referer, quality, type, headers, extractorData, kid, key)
        else ExtractorLink(source, name, url, referer, quality, headers, extractorData, type)
        audio?.let { saved -> link.audioTracks = saved.map { a -> newAudioFile(a.url) { headers = a.headers } } }
        return link
    }

    companion object {
        fun of(l: ExtractorLink) = CachedLink(
            l.source, l.name, l.url, l.referer, l.quality, l.headers, l.type, l.extractorData,
            (l as? DrmExtractorLink)?.kid, (l as? DrmExtractorLink)?.key,
            l.audioTracks.map { CachedAudio(it.url, it.headers) },
        )
    }
}

data class CachedAudio(
    @JsonProperty("url") val url: String,
    @JsonProperty("headers") val headers: Map<String, String>? = null,
)

data class CachedSubtitle(
    @JsonProperty("lang") val lang: String,
    @JsonProperty("url") val url: String,
    @JsonProperty("headers") val headers: Map<String, String>? = null,
) {
    suspend fun toSubtitle(): SubtitleFile = newSubtitleFile(lang, url) { this@CachedSubtitle.headers?.let { headers = it } }

    companion object {
        fun of(s: SubtitleFile) = CachedSubtitle(s.lang, s.url, s.headers)
    }
}

data class CachedLinks(
    @JsonProperty("savedAt") val savedAt: Long,
    @JsonProperty("links") val links: List<CachedLink>,
    @JsonProperty("subtitles") val subtitles: List<CachedSubtitle>,
    /** The link that played last for this episode. */
    @JsonProperty("lastPlayedUrl") val lastPlayedUrl: String? = null,
    /** The search ran to its end. False: it was stopped, so there may be more to find. */
    @JsonProperty("complete") val complete: Boolean = true,
)

/**
 * The sources found for each episode, in a database: the title's page saves them while it finds
 * them and the player starts with them, instead of searching every site again. Kept for a day,
 * as links from many hosts expire.
 */
object LinkCache {
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    /** A stopped search is carried on within this time; later, half a list of old links isn't worth it. */
    private const val MAX_UNFINISHED_MS = 60L * 60 * 1000

    /** Null when it can't be opened: sources are then searched for each time, and everything else works. */
    private val db: SQLiteConnection? by lazy {
        val file = File(AppDirs.data, "sources.db")
        runCatching { open(file) }.recoverCatching {
            // Damaged: these are only saved searches, so start over
            listOf("", "-wal", "-shm").forEach { File(file.path + it).delete() }
            open(file)
        }.onFailure { System.err.println("Could not open ${file.name}: $it") }.getOrNull()
    }

    internal fun open(file: File): SQLiteConnection {
        file.parentFile.mkdirs()
        val db = BundledSQLiteDriver().open(file.path)
        try {
            db.execSQL("PRAGMA journal_mode = WAL")
            db.execSQL("PRAGMA synchronous = NORMAL")
            db.execSQL("CREATE TABLE IF NOT EXISTS episodes (id TEXT PRIMARY KEY, saved_at INTEGER NOT NULL, complete INTEGER NOT NULL, last_played TEXT, subtitles TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS sources (episode TEXT NOT NULL, position INTEGER NOT NULL, link TEXT NOT NULL, PRIMARY KEY (episode, position)) WITHOUT ROWID")
            db.transaction { importJson(db, File(file.parentFile, OLD_FILE)) }
            val oldest = System.currentTimeMillis() - MAX_AGE_MS
            db.transaction {
                db.run("DELETE FROM sources WHERE episode IN (SELECT id FROM episodes WHERE saved_at < ?)", oldest)
                db.run("DELETE FROM episodes WHERE saved_at < ?", oldest)
            }
        } catch (t: Throwable) {
            db.close()
            throw t
        }
        // Its contents are in the database now
        File(file.parentFile, OLD_FILE).delete()
        return db
    }

    /** Versions up to 1.2.17 kept these in a JSON file. */
    private const val OLD_FILE = "link-cache.json"
    private fun importJson(db: SQLiteConnection, file: File) {
        if (!file.exists()) return
        val old = runCatching { jsonMapper.readValue(file, object : TypeReference<Map<String, CachedLinks>>() {}) }.getOrNull() ?: return
        old.filterValues { System.currentTimeMillis() - it.savedAt < MAX_AGE_MS }.forEach { (id, saved) -> write(db, id, saved) }
    }

    private fun write(db: SQLiteConnection, id: String, saved: CachedLinks) {
        db.run(
            "INSERT OR REPLACE INTO episodes (id, saved_at, complete, last_played, subtitles) VALUES (?, ?, ?, ?, ?)",
            id, saved.savedAt, if (saved.complete) 1L else 0L, saved.lastPlayedUrl, jsonMapper.writeValueAsString(saved.subtitles),
        )
        db.run("DELETE FROM sources WHERE episode = ?", id)
        db.prepare("INSERT INTO sources (episode, position, link) VALUES (?, ?, ?)").use { insert ->
            saved.links.forEachIndexed { i, link ->
                insert.bindText(1, id)
                insert.bindLong(2, i.toLong())
                insert.bindText(3, jsonMapper.writeValueAsString(link))
                insert.step()
                insert.reset()
            }
        }
    }

    internal fun read(db: SQLiteConnection, id: String): CachedLinks? {
        val links = db.prepare("SELECT link FROM sources WHERE episode = ? ORDER BY position").use { rows ->
            rows.bindText(1, id)
            buildList { while (rows.step()) add(jsonMapper.readValue(rows.getText(0), CachedLink::class.java)) }
        }
        return db.prepare("SELECT saved_at, complete, last_played, subtitles FROM episodes WHERE id = ?").use { row ->
            row.bindText(1, id)
            if (!row.step()) return null
            CachedLinks(
                savedAt = row.getLong(0),
                links = links,
                subtitles = jsonMapper.readValue(row.getText(3), object : TypeReference<List<CachedSubtitle>>() {}),
                lastPlayedUrl = if (row.isNull(2)) null else row.getText(2),
                complete = row.getLong(1) != 0L,
            )
        }
    }

    private fun SQLiteConnection.run(sql: String, vararg values: Any?) = prepare(sql).use { statement ->
        values.forEachIndexed { i, value ->
            when (value) {
                null -> statement.bindNull(i + 1)
                is Long -> statement.bindLong(i + 1, value)
                else -> statement.bindText(i + 1, value.toString())
            }
        }
        statement.step()
    }

    private inline fun SQLiteConnection.transaction(block: () -> Unit) {
        execSQL("BEGIN IMMEDIATE")
        try {
            block()
            execSQL("COMMIT")
        } catch (t: Throwable) {
            runCatching { execSQL("ROLLBACK") }
            throw t
        }
    }

    /** One caller at a time. A failure (a full disk, say) only means these sources aren't saved. */
    @Synchronized
    private fun <T> use(block: (SQLiteConnection) -> T): T? =
        db?.let { db -> runCatching { block(db) }.onFailure { System.err.println("Saved sources: $it") }.getOrNull() }

    internal fun key(apiName: String, episodeData: String): String =
        MessageDigest.getInstance("SHA-1").digest("$apiName|$episodeData".toByteArray()).joinToString("") { "%02x".format(it) }

    private fun CachedLinks.usable(): Boolean =
        links.isNotEmpty() && links.none { FreshLinks.expired(it.url) || (it.audio == null && FreshLinks.startsRefused(it.url)) } &&
            System.currentTimeMillis() - savedAt < if (complete) MAX_AGE_MS else MAX_UNFINISHED_MS

    /** The saved sources, if fresh enough to use. */
    fun get(apiName: String, episodeData: String): CachedLinks? =
        use { db -> read(db, key(apiName, episodeData)) }?.takeIf { it.usable() }

    /** Saves what a search has found; not [complete] while it's going on, or when it was stopped. */
    fun put(
        apiName: String, episodeData: String, links: List<ExtractorLink>, subtitles: List<SubtitleFile>,
        lastPlayedUrl: String?, complete: Boolean = true,
    ) {
        if (links.isEmpty()) return
        val id = key(apiName, episodeData)
        use { db ->
            db.transaction {
                val before = read(db, id)
                // The first finds of a new search don't replace a whole list; its end does
                if (!complete && before != null && before.complete && before.usable()) return@transaction
                write(db, id, CachedLinks(System.currentTimeMillis(), links.map(CachedLink::of), subtitles.map(CachedSubtitle::of), lastPlayedUrl ?: before?.lastPlayedUrl, complete))
            }
        }
    }

    fun markPlayed(apiName: String, episodeData: String, url: String) {
        use { db -> db.run("UPDATE episodes SET last_played = ? WHERE id = ?", url, key(apiName, episodeData)) }
    }

    fun remove(apiName: String, episodeData: String) {
        val id = key(apiName, episodeData)
        use { db ->
            db.transaction {
                db.run("DELETE FROM sources WHERE episode = ?", id)
                db.run("DELETE FROM episodes WHERE id = ?", id)
            }
        }
    }
}
