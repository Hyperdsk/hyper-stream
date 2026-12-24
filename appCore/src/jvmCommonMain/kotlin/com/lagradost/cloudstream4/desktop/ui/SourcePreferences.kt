package com.lagradost.cloudstream4.desktop.ui

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream4.desktop.data.AppSettings
import com.lagradost.cloudstream4.desktop.data.SettingsStore

/**
 * Which source plays first: by quality (highest, or a chosen one first), by servers the user
 * starred, and never by servers the user avoids unless nothing else is left.
 */
object SourcePreferences {
    /** The names a preference can match: the provider ("MovieBox") and the server ("Hub-Cloud"). */
    fun names(info: SourceInfo): List<String> = listOfNotNull(info.provider, info.server).map { it.trim() }.filter { it.isNotBlank() }

    /** The qualities a user can limit sources to. The lowest takes in everything under it too. */
    val QUALITIES = listOf(2160 to "4K", 1440 to "1440p", 1080 to "1080p", 720 to "720p", 480 to "480p or lower")

    /** The entry of [QUALITIES] a link's quality belongs to; null when the extension didn't say. */
    fun qualityGroup(quality: Int): Int? = when {
        quality <= 0 || quality == Qualities.Unknown.value -> null
        else -> QUALITIES.firstOrNull { quality >= it.first }?.first ?: QUALITIES.last().first
    }

    /** Whether a source of this quality is one the user wants to see. */
    fun allows(quality: Int, settings: AppSettings = SettingsStore.state.value): Boolean =
        settings.sourceQualities.isEmpty() || qualityGroup(quality) in settings.sourceQualities

    /**
     * The links to use and the ones to hide, by the chosen qualities. Once the search is [done]
     * and none has a chosen quality, the others are used: better than a title that can't play.
     */
    fun split(links: List<ExtractorLink>, done: Boolean, settings: AppSettings = SettingsStore.state.value): Pair<List<ExtractorLink>, List<ExtractorLink>> {
        val (wanted, other) = links.partition { allows(it.quality, settings) }
        return if (wanted.isEmpty() && done) other to emptyList() else wanted to other
    }

    /** "1080p, 720p", or null when every quality is allowed. */
    fun chosenQualities(settings: AppSettings): String? =
        QUALITIES.filter { it.first in settings.sourceQualities }.joinToString { it.second }.ifEmpty { null }

    /** Position in the preferred list, or null when none of the source's names is preferred. */
    fun preferredRank(info: SourceInfo, settings: AppSettings): Int? =
        settings.preferredSources.indexOfFirst { p -> names(info).any { it.equals(p, ignoreCase = true) } }.takeIf { it >= 0 }

    fun isAvoided(info: SourceInfo, settings: AppSettings): Boolean =
        settings.avoidedSources.any { a -> names(info).any { it.equals(a, ignoreCase = true) } }

    /**
     * Quality order. With a chosen quality: that one first, then the nearest lower ones, then
     * higher ones from the nearest up. With none chosen: highest first.
     */
    private fun qualityKey(quality: Int, preferred: Int?): Pair<Int, Int> = when {
        preferred == null -> 0 to -quality
        quality == preferred -> 0 to 0
        quality < preferred -> 1 to -quality
        else -> 2 to quality
    }

    /** Orders link indices best first. */
    fun order(links: List<ExtractorLink>, indices: Collection<Int>, settings: AppSettings = SettingsStore.state.value): List<Int> {
        val infos = indices.associateWith { links[it].info() }
        val byQuality = compareBy<Int>({ qualityKey(links[it].quality, settings.preferredQuality).first },
            { qualityKey(links[it].quality, settings.preferredQuality).second })
        val byServer = compareBy<Int> { preferredRank(infos.getValue(it), settings) ?: Int.MAX_VALUE }
        val avoidedLast = compareBy<Int> { isAvoided(infos.getValue(it), settings) }
        val main = if (settings.sourceOrder == "servers") byServer.then(byQuality) else byQuality.then(byServer)
        return indices.sortedWith(avoidedLast.then(main))
    }

    /** Whether a source is what the user is waiting for: a preferred server, or the wanted quality. */
    fun matches(link: ExtractorLink, settings: AppSettings = SettingsStore.state.value): Boolean {
        val info = link.info()
        if (isAvoided(info, settings)) return false
        if (preferredRank(info, settings) != null) return true
        val wanted = settings.preferredQuality?.takeIf { allows(it, settings) }
        // Limited to some qualities: the highest of them is as good as it gets
        if (wanted == null && settings.sourceQualities.isNotEmpty()) return qualityGroup(link.quality) == settings.sourceQualities.max()
        return link.quality == (wanted ?: 2160)
    }

    fun togglePreferred(name: String) = SettingsStore.update { s ->
        val has = s.preferredSources.any { it.equals(name, ignoreCase = true) }
        s.copy(
            preferredSources = if (has) s.preferredSources.filterNot { it.equals(name, ignoreCase = true) } else s.preferredSources + name,
            avoidedSources = s.avoidedSources.filterNot { it.equals(name, ignoreCase = true) },
        )
    }

    fun toggleAvoided(name: String) = SettingsStore.update { s ->
        val has = s.avoidedSources.any { it.equals(name, ignoreCase = true) }
        s.copy(
            avoidedSources = if (has) s.avoidedSources.filterNot { it.equals(name, ignoreCase = true) } else s.avoidedSources + name,
            preferredSources = s.preferredSources.filterNot { it.equals(name, ignoreCase = true) },
        )
    }

    fun moveUp(name: String) = SettingsStore.update { s ->
        val i = s.preferredSources.indexOf(name)
        if (i <= 0) s else s.copy(preferredSources = s.preferredSources.toMutableList().apply { add(i - 1, removeAt(i)) })
    }
}
