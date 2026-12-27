package com.lagradost.cloudstream4.desktop.data

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.desktop.meta.CatalogKind
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.ui.AlsoOn
import java.util.concurrent.ConcurrentHashMap

/** Which extension a title from Discover opens on. */
object ExtensionChoice {
    /** The types an extension lists for each kind. */
    private fun fits(kind: CatalogKind, types: Set<TvType>) = when (kind) {
        CatalogKind.Movies -> TvType.Movie in types
        CatalogKind.Shows -> types.any { it in setOf(TvType.TvSeries, TvType.AsianDrama, TvType.Cartoon, TvType.Documentary) }
        CatalogKind.Anime -> types.any { it in setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA) }
    }

    /**
     * The extensions to open [title] on, most wanted first: where it was watched, then the
     * favorites, then the one used last for its kind. [available] gives each one's types.
     */
    fun usual(title: CatalogTitle, library: LibraryState, favorites: List<String>, available: Map<String, Set<TvType>>): List<String> {
        val keys = (listOf(title.name) + title.otherNames).map { titleKey(it, title.series) }.toSet()
        val recent = library.history.sortedByDescending { it.updatedAt }
        val watched = recent.filter { it.titleKey in keys && yearsAgree(title.year, titleYear(it.name)) }.map { it.apiName }
        val last = recent.firstOrNull { (it.season != null || it.episode != null) == title.series && available[it.apiName]?.let { types -> fits(title.kind, types) } == true }
        return (watched + favorites + listOfNotNull(last?.apiName)).distinct().filter { it in available }
    }

    fun isFavorite(name: String, settings: AppSettings) = name in settings.favoriteExtensions

    fun toggleFavorite(name: String) = SettingsStore.update {
        it.copy(favoriteExtensions = if (name in it.favoriteExtensions) it.favoriteExtensions - name else it.favoriteExtensions + name)
    }

    fun moveUp(name: String) = SettingsStore.update {
        val i = it.favoriteExtensions.indexOf(name)
        if (i <= 0) it else it.copy(favoriteExtensions = it.favoriteExtensions.toMutableList().apply { add(i - 1, removeAt(i)) })
    }
}

/** The extensions a title was found on, and those that answered they don't have it. */
data class TitlePlaces(
    @JsonProperty("found") val found: List<AlsoOn>,
    @JsonProperty("searched") val searched: Set<String>,
    @JsonProperty("at") val at: Long,
)

/** Remembered for a few days, so a title opened again doesn't ask every extension again. */
object TitlePlacesStore {
    private const val MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000
    private val file = jsonFile<Map<String, TitlePlaces>>("title-places.json") { emptyMap() }
    private val all by lazy { ConcurrentHashMap(file.read()) }

    fun get(key: String, now: Long = System.currentTimeMillis()): TitlePlaces? = all[key]?.takeIf { now - it.at in 0 until MAX_AGE_MS }

    fun put(key: String, places: TitlePlaces) {
        all[key] = places
        all.entries.removeIf { places.at - it.value.at > MAX_AGE_MS }
        file.writeSoon { HashMap(all) }
    }
}
