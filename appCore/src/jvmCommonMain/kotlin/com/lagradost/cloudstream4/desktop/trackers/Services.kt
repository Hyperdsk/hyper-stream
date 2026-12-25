package com.lagradost.cloudstream4.desktop.trackers

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64

internal class Answer(val code: Int, val json: JsonNode)

/** For tests: a server standing in for all three. */
private fun at(address: String): String = System.getProperty("hyperstream.trackerUrl")?.let { it + URI(address).rawPath + (URI(address).rawQuery?.let { q -> "?$q" } ?: "") } ?: address

private suspend fun call(url: String, method: String = "GET", body: RequestBody? = null, headers: Map<String, String> = emptyMap()): Answer = withContext(Dispatchers.IO) {
    val request = Request.Builder().url(at(url)).method(method, body).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
    app.baseClient.newCall(request).execute().use { r ->
        val text = r.body.string()
        Answer(r.code, runCatching { jsonMapper.readTree(text) }.getOrNull() ?: jsonMapper.createObjectNode())
    }
}

private fun json(value: Any?) = jsonMapper.writeValueAsString(value).toRequestBody("application/json".toMediaType())
private fun form(vararg fields: Pair<String, String>) = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
private fun bearer(account: TrackerAccount) = mapOf("Authorization" to "Bearer ${account.token}")

/** Refused sign-ins end the connection; anything else that failed is tried again later. */
private fun Answer.check(): Answer = when (code) {
    in 200..299 -> this
    401 -> throw SignedOutException()
    else -> throw java.io.IOException("Error $code")
}

private fun tokens(json: JsonNode, name: String?, oldRefresh: String? = null) = TrackerAccount(
    json.path("access_token").asText().ifEmpty { throw java.io.IOException("No sign-in came back.") },
    json.path("refresh_token").asText().ifEmpty { oldRefresh },
    json.path("expires_in").asLong(0).takeIf { it > 0 }?.let { System.currentTimeMillis() + it * 1000 },
    name,
)

/** Films and shows. Signs in with a code typed at trakt.tv, so it works on a TV too. */
internal object Trakt : Tracker {
    private const val API = "https://api.trakt.tv"
    private val id get() = TrackerIds.traktId
    private val secret get() = TrackerIds.traktSecret
    override val name = "Trakt"
    override val available get() = id.isNotEmpty() && secret.isNotEmpty()
    override val animeOnly = false

    private fun headers(account: TrackerAccount? = null) = mapOf("trakt-api-version" to "2", "trakt-api-key" to id) + (account?.let(::bearer) ?: emptyMap())

    data class Code(val device: String, val user: String, val page: String, val everySeconds: Int, val until: Long)

    suspend fun code(): Code {
        val a = call("$API/oauth/device/code", "POST", json(mapOf("client_id" to id)), headers()).check().json
        return Code(a["device_code"].asText(), a["user_code"].asText(), a["verification_url"].asText(), a.path("interval").asInt(5), System.currentTimeMillis() + a.path("expires_in").asLong(600) * 1000)
    }

    /** Waits until the code was typed at Trakt. */
    suspend fun await(code: Code): TrackerAccount {
        var wait = code.everySeconds
        while (System.currentTimeMillis() < code.until) {
            delay(wait * 1000L)
            val a = runCatching { call("$API/oauth/device/token", "POST", json(mapOf("code" to code.device, "client_id" to id, "client_secret" to secret)), headers()) }
                .getOrElse { if (it is java.io.IOException) null else throw it } ?: continue
            when (a.code) {
                200 -> {
                    val account = tokens(a.json, null)
                    val user = runCatching { call("$API/users/settings", headers = headers(account)).check().json.path("user").path("username").asText() }.getOrNull()
                    return account.copy(name = user?.ifEmpty { null })
                }
                // Not typed yet
                400 -> {}
                429 -> wait++
                418 -> throw java.io.IOException("Trakt was told not to connect.")
                404, 409, 410 -> throw java.io.IOException("The code is no longer valid. Ask for a new one.")
            }
        }
        throw java.io.IOException("The code is no longer valid. Ask for a new one.")
    }

    override suspend fun refresh(account: TrackerAccount): TrackerAccount {
        val a = call("$API/oauth/token", "POST", json(mapOf(
            "refresh_token" to (account.refresh ?: throw SignedOutException()), "client_id" to id, "client_secret" to secret,
            "redirect_uri" to "urn:ietf:wg:oauth:2.0:oob", "grant_type" to "refresh_token",
        )), headers())
        if (a.code == 400) throw SignedOutException()
        return tokens(a.check().json, account.name, account.refresh)
    }

    override suspend fun send(account: TrackerAccount, item: WatchedItem) {
        val ids = buildMap<String, Any> {
            item.imdb?.let { put("imdb", it) }
            item.tmdb?.toIntOrNull()?.let { put("tmdb", it) }
        }
        val at = Instant.ofEpochMilli(item.at).toString()
        val title = mapOf("title" to item.title, "year" to item.year, "ids" to ids)
        val body = if (item.season == null) mapOf("movies" to listOf(title + ("watched_at" to at)))
        else mapOf("shows" to listOf(title + ("seasons" to listOf(mapOf("number" to item.season, "episodes" to item.episodes.map { mapOf("number" to it, "watched_at" to at) })))))
        val answer = call("$API/sync/history", "POST", json(body), headers(account))
        if (answer.code == 404 || answer.code == 422) throw NotTrackedException("Trakt can't take ${item.title}.")
        val a = answer.check().json
        // It takes one change a second
        delay(1_000)
        if (a.path("added").sumOf { it.asInt() } == 0) throw NotTrackedException("Trakt doesn't know ${item.title}.")
    }
}

private fun random(length: Int): String = ByteArray(length).also(SecureRandom()::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

/** What to save for an anime after [episode] of [total]: never fewer episodes than it has already. */
internal fun animeProgress(episode: Int, seen: Int, total: Int?): Pair<Int, Boolean>? {
    if (episode <= seen) return null
    // Counted on from an earlier season: not this entry's numbers
    if (total != null && total > 0 && episode > total) return null
    return episode to (total != null && total > 0 && episode == total)
}

/** Anime. The site shows a code to paste into the app. */
internal object AniList : Tracker {
    private const val API = "https://graphql.anilist.co"
    override val name = "AniList"
    override val available get() = TrackerIds.aniListId.isNotEmpty()
    override val animeOnly = true
    val page: String get() = "https://anilist.co/api/v2/oauth/authorize?client_id=${TrackerIds.aniListId}&response_type=token"

    private suspend fun ask(account: TrackerAccount, query: String, variables: Map<String, Any?>): JsonNode {
        val a = call(API, "POST", json(mapOf("query" to query, "variables" to variables)), bearer(account))
        // AniList answers 400 for a token it doesn't know
        if (a.code == 400 && a.json.path("errors").any { "token" in it.path("message").asText().lowercase() }) throw SignedOutException()
        if (a.code == 404) throw NotTrackedException("AniList doesn't have it.")
        return a.check().json.path("data")
    }

    suspend fun connect(pasted: String): TrackerAccount {
        val token = pasted.trim().substringAfter("access_token=").substringBefore('&')
        if (token.length < 40 || token.any(Char::isWhitespace)) throw java.io.IOException("That isn't the whole code. Copy all of it from AniList's page.")
        val account = TrackerAccount(token)
        val user = try { ask(account, "query { Viewer { name } }", emptyMap()) } catch (_: SignedOutException) { throw java.io.IOException("AniList doesn't accept this code.") }
        return account.copy(name = user.path("Viewer").path("name").asText().ifEmpty { null })
    }

    override suspend fun send(account: TrackerAccount, item: WatchedItem) {
        // An id from the extension is for the season it lists; one looked up by title, for the first
        val by = item.aniList?.let { "id" to it } ?: item.mal?.let { "idMal" to it } ?: throw NotTrackedException("No AniList entry for ${item.title}.")
        val media = ask(account, "query(\$id: Int) { Media(${by.first}: \$id, type: ANIME) { id episodes mediaListEntry { progress status } } }", mapOf("id" to by.second)).path("Media")
        if (!media.path("id").isNumber) throw NotTrackedException("AniList doesn't have it.")
        val entry = media.path("mediaListEntry")
        // Watching it again keeps the finished entry as it is
        if (entry.path("status").asText() == "COMPLETED") return
        val (progress, all) = animeProgress(item.episodes.maxOrNull() ?: 1, entry.path("progress").asInt(0), media.path("episodes").asInt(0).takeIf { it > 0 }) ?: return
        ask(account, "mutation(\$id: Int, \$progress: Int, \$status: MediaListStatus) { SaveMediaListEntry(mediaId: \$id, progress: \$progress, status: \$status) { id } }",
            mapOf("id" to media["id"].asInt(), "progress" to progress, "status" to if (all) "COMPLETED" else "CURRENT"))
    }
}

/** Anime. After allowing it, the browser goes to an address that is pasted into the app. */
internal object MyAnimeList : Tracker {
    private const val SITE = "https://myanimelist.net"
    private const val API = "https://api.myanimelist.net/v2"
    /** As registered for the app. Nothing answers there: only its address matters. */
    const val REDIRECT = "http://localhost/hyperstream"
    override val name = "MyAnimeList"
    override val available get() = TrackerIds.malId.isNotEmpty()
    override val animeOnly = true

    /** One attempt at signing in: MyAnimeList takes the code only with [verifier]. */
    class Attempt {
        val verifier = random(64)
        val state = random(16)
        val page: String get() = "$SITE/v1/oauth2/authorize?response_type=code&client_id=${TrackerIds.malId}&code_challenge=$verifier&code_challenge_method=plain&state=$state&redirect_uri=" + java.net.URLEncoder.encode(REDIRECT, "UTF-8")
    }

    suspend fun connect(attempt: Attempt, pasted: String): TrackerAccount {
        val fields = pasted.trim().substringAfter('?', "").substringBefore('#').split('&').filter { '=' in it }
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val code = fields["code"]?.takeIf { it.isNotEmpty() } ?: throw java.io.IOException("That isn't the address. Copy the whole address of the page you were sent to.")
        if (fields["state"] != attempt.state) throw java.io.IOException("That address is from an earlier try. Open the page again.")
        val a = call("$SITE/v1/oauth2/token", "POST", form(
            "client_id" to TrackerIds.malId, "grant_type" to "authorization_code", "code" to code, "code_verifier" to attempt.verifier, "redirect_uri" to REDIRECT,
        ))
        if (a.code !in 200..299) throw java.io.IOException("MyAnimeList didn't accept it. Open the page again.")
        val account = tokens(a.json, null)
        val user = runCatching { call("$API/users/@me", headers = bearer(account)).check().json.path("name").asText() }.getOrNull()
        return account.copy(name = user?.ifEmpty { null })
    }

    override suspend fun refresh(account: TrackerAccount): TrackerAccount {
        val a = call("$SITE/v1/oauth2/token", "POST", form("client_id" to TrackerIds.malId, "grant_type" to "refresh_token", "refresh_token" to (account.refresh ?: throw SignedOutException())))
        if (a.code == 400) throw SignedOutException()
        return tokens(a.check().json, account.name, account.refresh)
    }

    override suspend fun send(account: TrackerAccount, item: WatchedItem) {
        val id = item.mal ?: throw NotTrackedException("No MyAnimeList entry for ${item.title}.")
        val a = call("$API/anime/$id?fields=num_episodes,my_list_status", headers = bearer(account))
        if (a.code == 404) throw NotTrackedException("MyAnimeList doesn't have it.")
        val anime = a.check().json
        val entry = anime.path("my_list_status")
        if (entry.path("status").asText() == "completed") return
        val (progress, all) = animeProgress(item.episodes.maxOrNull() ?: 1, entry.path("num_episodes_watched").asInt(0), anime.path("num_episodes").asInt(0).takeIf { it > 0 }) ?: return
        call("$API/anime/$id/my_list_status", "PUT", form("status" to if (all) "completed" else "watching", "num_watched_episodes" to "$progress"), bearer(account)).check()
    }
}
