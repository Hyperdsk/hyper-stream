package com.lagradost.cloudstream4.desktop.meta

import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** What parents and sensitive viewers want to know of a title before it starts. */
data class ContentGuide(
    /** "PG-13 (US)" */
    val rating: String?,
    /** "Violence", "Drug use". Without any, nobody noted them, which doesn't mean there's nothing. */
    val warnings: List<String>,
    val source: String,
) {
    companion object {
        /** Countries that rate in English, whose ratings are the best known. */
        internal val COUNTRIES = listOf("US" to "US", "GB" to "UK", "IN" to "India", "CA" to "Canada", "AU" to "Australia", "IE" to "Ireland")

        /** Whole words only: "nonviolence" isn't violence. */
        private val TOPICS = listOf(
            "Violence" to "violence|violent|brutality|murder|massacre|torture|fighting|beating|war crimes?",
            "Blood and gore" to "gore|gory|blood|bloody|blood splatter|dismemberment|decapitation|mutilation|cannibalism|body horror",
            "Sex and nudity" to "sex|sexual content|sexual references|sex scene|nudity|female nudity|male nudity|sexuality|erotic|erotica|softcore",
            "Sexual violence" to "rape|sexual violence|sexual assault|sexual abuse|gang rape|child sexual abuse",
            "Strong language" to "strong language|language|profanity|swearing|cursing",
            "Drugs and alcohol" to "drugs?|drug use|drug abuse|drug addiction|substance abuse|substances|alcoholism|heroin|cocaine|smoking|overdose",
            "Suicide and self-harm" to "suicide|suicide attempt|self[- ]harm|self mutilation|suicidal",
            "Abuse" to "child abuse|domestic violence|domestic abuse|animal cruelty|animal abuse|abusive (?:husband|father|relationship)",
            "Frightening scenes" to "threat|horror|jump scare|frightening scenes|demonic possession|disturbing|psychological horror",
        ).map { (topic, words) -> topic to Regex("(?<![\\p{L}-])(?:$words)(?![\\p{L}-])", RegexOption.IGNORE_CASE) }

        internal fun topics(words: List<String>): List<String> = TOPICS.filter { (_, of) -> words.any(of::containsMatchIn) }.map { it.first }

        private val known = ConcurrentHashMap<String, ContentGuide>()

        /** For the title with this IMDb id, or null when nothing is known. */
        suspend fun of(imdbId: String): ContentGuide? {
            if (!Regex("tt\\d{5,12}").matches(imdbId)) return null
            known[imdbId]?.let { return it }
            val better = if (Tmdb.available) CatalogSources.attempt { Tmdb.content(imdbId) }.getOrNull()?.takeIf { it.rating != null || it.warnings.isNotEmpty() } else null
            return (better ?: CatalogSources.attempt { wikidata(imdbId) }.getOrNull())?.also { known[imdbId] = it }
        }

        /** Only the rating, and mostly of films: all there is to ask without a key. */
        private suspend fun wikidata(imdbId: String): ContentGuide? = withContext(Dispatchers.IO) {
            val query = "SELECT ?mpaLabel ?bbfcLabel WHERE { ?t wdt:P345 \"$imdbId\". OPTIONAL { ?t wdt:P1657 ?mpa } OPTIONAL { ?t wdt:P2629 ?bbfc } SERVICE wikibase:label { bd:serviceParam wikibase:language \"en\". } } LIMIT 1"
            val answer = app.get(
                "https://query.wikidata.org/sparql?query=" + URLEncoder.encode(query, "UTF-8"),
                headers = mapOf("Accept" to "application/sparql-results+json", "User-Agent" to "HyperStream (media player)"), timeout = 15,
            )
            if (answer.isSuccessful) parseWikidata(answer.text) else null
        }

        internal fun parseWikidata(text: String): ContentGuide? {
            val row = jsonMapper.readTree(text).path("results").path("bindings").firstOrNull() ?: return null
            fun value(name: String) = row.path(name).path("value").asText().takeIf { it.isNotBlank() && !Regex("Q\\d+").matches(it) }
            val rating = value("mpaLabel")?.let { "$it (US)" } ?: value("bbfcLabel")?.let { "${it.removeSuffix(" certificate")} (UK)" } ?: return null
            return ContentGuide(rating, emptyList(), "Wikidata")
        }
    }
}
