package com.lagradost.cloudstream4.desktop.player

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.getImdbId
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream4.desktop.meta.Imdb
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Subtitles from OpenSubtitles, for videos whose source has none in the language wanted. Found by
 * the title's IMDb id through Stremio's OpenSubtitles service, which needs no account or key and
 * hands out the files already converted to UTF-8.
 */
object OnlineSubtitles {
    private const val SERVICE = "https://opensubtitles-v3.strem.io/subtitles"

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class Response(@JsonProperty("subtitles") val subtitles: List<Item> = emptyList())

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class Item(
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("lang") val lang: String? = null,
    )

    /** Thrown with a message to show when nothing can be searched. */
    class NotFound(message: String) : Exception(message)

    /** The subtitles for [episode] of [show], most wanted language first. */
    suspend fun search(show: LoadResponse, episode: PlayableEpisode, preferredLanguage: String?): List<SubtitleFile> =
        withContext(Dispatchers.IO) {
            val imdb = runCatching { show.getImdbId() }.getOrNull()?.takeIf { it.startsWith("tt") }
                ?: runCatching { Imdb.findId(show.name, show.year, show.type) }.getOrNull()
                ?: throw NotFound("Couldn't find this title on IMDb, which OpenSubtitles needs.")
            val url = if (isSeries(show)) {
                "$SERVICE/series/$imdb:${episode.season ?: 1}:${episode.episode ?: 1}.json"
            } else {
                "$SERVICE/movie/$imdb.json"
            }
            val items = jsonMapper.readValue(app.get(url).text, Response::class.java).subtitles
            val subs = items.mapNotNull { item ->
                val link = item.url?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
                newSubtitleFile(languageName(item.lang), link)
            }.distinctBy { it.url }
            // The remembered language first, then the rest by name
            subs.sortedWith(compareBy({ !matches(it.lang, preferredLanguage) }, { it.lang }))
        }

    private fun isSeries(show: LoadResponse) = when {
        show is TvSeriesLoadResponse || show is AnimeLoadResponse -> show.type != TvType.Movie && show.type != TvType.AnimeMovie
        else -> false
    }

    private fun matches(lang: String, preferred: String?) =
        preferred != null && lang.lowercase().startsWith(preferred.lowercase())

    /** OpenSubtitles' language codes are ISO 639-2 (bibliographic), plus a few of its own. */
    private val names = mapOf(
        "eng" to "English", "spa" to "Spanish", "spn" to "Spanish (Latin America)", "ea" to "Spanish (Latin America)",
        "por" to "Portuguese", "pob" to "Portuguese (Brazil)", "pb" to "Portuguese (Brazil)",
        "fre" to "French", "fra" to "French", "ger" to "German", "deu" to "German", "ita" to "Italian", "dut" to "Dutch", "nld" to "Dutch",
        "ara" to "Arabic", "hin" to "Hindi", "urd" to "Urdu", "ben" to "Bengali", "tam" to "Tamil", "tel" to "Telugu",
        "mal" to "Malayalam", "kan" to "Kannada", "mar" to "Marathi", "pan" to "Punjabi", "per" to "Persian", "fas" to "Persian",
        "tur" to "Turkish", "rus" to "Russian", "ukr" to "Ukrainian", "pol" to "Polish", "cze" to "Czech", "ces" to "Czech",
        "slo" to "Slovak", "slk" to "Slovak", "hun" to "Hungarian", "rum" to "Romanian", "ron" to "Romanian", "bul" to "Bulgarian",
        "gre" to "Greek", "ell" to "Greek", "heb" to "Hebrew", "scc" to "Serbian", "srp" to "Serbian", "hrv" to "Croatian",
        "bos" to "Bosnian", "slv" to "Slovenian", "alb" to "Albanian", "sqi" to "Albanian", "mac" to "Macedonian",
        "swe" to "Swedish", "nor" to "Norwegian", "dan" to "Danish", "fin" to "Finnish", "ice" to "Icelandic", "est" to "Estonian",
        "lav" to "Latvian", "lit" to "Lithuanian", "chi" to "Chinese (simplified)", "zhs" to "Chinese (simplified)",
        "zht" to "Chinese (traditional)", "zhe" to "Chinese (bilingual)", "ze" to "Chinese (bilingual)", "jpn" to "Japanese", "kor" to "Korean",
        "vie" to "Vietnamese", "tha" to "Thai", "ind" to "Indonesian", "may" to "Malay", "msa" to "Malay", "tgl" to "Tagalog",
        "sin" to "Sinhala", "nep" to "Nepali", "geo" to "Georgian", "arm" to "Armenian", "aze" to "Azerbaijani", "kaz" to "Kazakh",
        "baq" to "Basque", "cat" to "Catalan", "glg" to "Galician", "wel" to "Welsh", "gle" to "Irish", "afr" to "Afrikaans",
        "swa" to "Swahili", "amh" to "Amharic", "som" to "Somali", "khm" to "Khmer", "bur" to "Burmese", "mon" to "Mongolian",
        "pus" to "Pashto", "kur" to "Kurdish", "epo" to "Esperanto", "lat" to "Latin",
    )

    internal fun languageName(code: String?): String {
        val c = code?.trim()?.lowercase().orEmpty()
        if (c.isEmpty()) return "Unknown"
        names[c]?.let { return it }
        val fromJava = Locale.forLanguageTag(c).getDisplayLanguage(Locale.ENGLISH)
        return fromJava.takeIf { it.isNotBlank() && !it.equals(c, ignoreCase = true) }?.substringBefore(',') ?: c.uppercase()
    }
}
