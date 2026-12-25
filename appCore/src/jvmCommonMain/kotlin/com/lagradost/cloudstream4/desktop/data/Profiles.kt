package com.lagradost.cloudstream4.desktop.data

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Someone who uses the app: a library, watch progress and recent searches of their own. */
data class Profile(
    @JsonProperty("id") val id: String,
    @JsonProperty("name") val name: String,
    /** Which of the picture colours it has. */
    @JsonProperty("color") val color: Int = 0,
    @JsonProperty("kids") val kids: Boolean = false,
    /** Kids: the oldest age rating it may open. */
    @JsonProperty("maxAge") val maxAge: Int = 12,
    /** Kids: the extensions it may use, by name. */
    @JsonProperty("extensions") val extensions: List<String> = emptyList(),
    /** On the main profile: the parents' PIN, salted and hashed. */
    @JsonProperty("pin") val pin: String? = null,
    @JsonProperty("updatedAt") val updatedAt: Long = 0,
) {
    @get:JsonIgnore val isMain: Boolean get() = id == Profiles.MAIN
    /** May this profile use the extension [name]? */
    fun allows(name: String): Boolean = !kids || name in extensions
}

data class ProfilesState(
    /** The main one first, the rest as they were added. */
    @JsonProperty("profiles") val profiles: List<Profile> = listOf(Profile(Profiles.MAIN, "Me")),
    @JsonProperty("activeId") val activeId: String = Profiles.MAIN,
    @JsonProperty("askAtStart") val askAtStart: Boolean = true,
    /** Someone forgot the PIN: it goes at this time. */
    @JsonProperty("pinResetAt") val pinResetAt: Long? = null,
) {
    @get:JsonIgnore val current: Profile get() = profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    @get:JsonIgnore val main: Profile get() = profiles.first { it.isMain }
    @get:JsonIgnore val hasPin: Boolean get() = main.pin != null
    /** Going from the profile in use to [to] needs the PIN: out of a kids profile. */
    fun needsPin(to: Profile): Boolean = hasPin && !to.kids && (current.kids || profiles.any { it.kids })
}

/**
 * The people using this app. The main profile's files are where the app always kept them; each other
 * profile has a folder. Settings, extensions and downloads are everyone's. A kids profile has only
 * the extensions chosen for it, and no Settings.
 */
object Profiles {
    const val MAIN = "main"
    const val MAX = 6
    private const val PIN_RESET_AFTER = 24 * 60 * 60 * 1000L

    // Ids become folder names, and can come from other devices. Before the saved profiles are read, which are checked with it
    private val ID = Regex("[a-z0-9]{8,40}")

    private val file = jsonFile<ProfilesState>("profiles.json") { ProfilesState() }
    private val _state = MutableStateFlow(checked(file.read()))
    val state: StateFlow<ProfilesState> = _state.asStateFlow()
    val current: Profile get() = _state.value.current

    /** Whether "Who's watching?" is up: when the app opens, or when asked for. */
    private val _choosing = MutableStateFlow(_state.value.let { it.askAtStart && it.profiles.size > 1 })
    val choosing: StateFlow<Boolean> = _choosing.asStateFlow()
    /** Asked for from inside the app, by someone already let into the profile in use. */
    @Volatile private var admitted: Boolean = !_choosing.value
    fun choose() { _choosing.value = true }
    fun doneChoosing() { admitted = true; _choosing.value = false }
    /** Whether the question can be left unanswered, going on with the profile in use. */
    val mayKeep: Boolean get() = admitted || !_state.value.needsPin(current)

    private val libraries = ConcurrentHashMap<String, LibraryData>()
    private val searches = ConcurrentHashMap<String, SearchList>()
    private fun folder(id: String) = if (id == MAIN) "" else "profiles/$id/"

    fun library(id: String): LibraryData = libraries.computeIfAbsent(id) { LibraryData(folder(it)) }
    fun searches(id: String): SearchList = searches.computeIfAbsent(id) { SearchList(folder(it)) }

    private fun checked(s: ProfilesState): ProfilesState {
        val list = s.profiles.filter { it.id == MAIN || ID.matches(it.id) }.distinctBy { it.id }
        val main = list.firstOrNull { it.isMain } ?: Profile(MAIN, "Me")
        val profiles = listOf(main) + list.filterNot { it.isMain }
        return s.copy(profiles = profiles, activeId = s.activeId.takeIf { id -> profiles.any { it.id == id } } ?: MAIN)
    }

    @Synchronized
    private fun update(change: (ProfilesState) -> ProfilesState) {
        val before = _state.value
        val next = checked(change(before))
        if (next == before) return
        _state.value = next
        file.write(next)
        if (before.current.id != next.current.id) {
            LibraryStore.use(library(next.current.id))
            SearchHistory.use(searches(next.current.id))
        }
        // Another choice of extensions: Home and Search look again
        if (before.current.id != next.current.id || before.current.extensions != next.current.extensions || before.current.kids != next.current.kids) {
            ExtensionManager.providersChanged()
        }
    }

    fun switchTo(id: String) = update { it.copy(activeId = id) }
    fun setAskAtStart(ask: Boolean) = update { it.copy(askAtStart = ask) }

    /** Adds [profile], or changes the one with its id. */
    fun save(profile: Profile) = update { s ->
        val changed = profile.copy(name = profile.name.trim().take(30).ifEmpty { "Profile" }, updatedAt = maxOf(System.currentTimeMillis(), profile.updatedAt + 1))
        when {
            s.profiles.any { it.id == profile.id } -> s.copy(profiles = s.profiles.map { if (it.id == profile.id) changed.copy(kids = changed.kids && !it.isMain, pin = it.pin) else it })
            s.profiles.size >= MAX -> s
            else -> s.copy(profiles = s.profiles + changed)
        }
    }

    fun newId(): String = UUID.randomUUID().toString().replace("-", "")

    /** Removes a profile with its library and progress. */
    fun remove(id: String) {
        if (id == MAIN || !ID.matches(id)) return
        update { s -> s.copy(profiles = s.profiles.filter { it.id != id }, activeId = if (s.activeId == id) MAIN else s.activeId) }
        val library = libraries.remove(id) ?: LibraryData(folder(id))
        library.deletePictures()
        searches.remove(id)
        // Saves still waiting would make the folder again
        JsonFile.flushAll()
        File(AppDirs.data, folder(id)).deleteRecursively()
    }

    /** Only the main profile is left, without a PIN: for taking over another account's. */
    fun clearAll() {
        _state.value.profiles.filterNot { it.isMain }.forEach { remove(it.id) }
        update { ProfilesState(askAtStart = it.askAtStart) }
    }

    // ---------- PIN ----------

    private fun setMainPin(pin: String?) = update { s ->
        s.copy(profiles = s.profiles.map { if (it.isMain) it.copy(pin = pin, updatedAt = maxOf(System.currentTimeMillis(), it.updatedAt + 1)) else it }, pinResetAt = null)
    }

    fun setPin(pin: String?) = setMainPin(pin?.let {
        require(it.length == 4 && it.all(Char::isDigit))
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        Base64.getEncoder().encodeToString(salt) + ":" + hash(it, salt)
    })

    private fun hash(pin: String, salt: ByteArray): String = Base64.getEncoder().encodeToString(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, 60_000, 256)).encoded,
    )

    @Volatile private var wrong = 0
    @Volatile private var waitUntil = 0L
    /** After five wrong PINs, a pause: seconds left of it. */
    fun pinWait(now: Long = System.currentTimeMillis()): Int = ((waitUntil - now + 999) / 1000).coerceAtLeast(0).toInt()

    /** Slow on purpose: call off the screen's thread. */
    fun checkPin(pin: String): Boolean {
        val saved = _state.value.main.pin ?: return true
        if (pinWait() > 0) return false
        val (salt, expected) = saved.split(':', limit = 2).takeIf { it.size == 2 } ?: return false
        val right = runCatching { hash(pin, Base64.getDecoder().decode(salt)) == expected }.getOrDefault(false)
        if (right) {
            wrong = 0
            // They remember it after all
            update { it.copy(pinResetAt = null) }
        } else if (++wrong >= 5) {
            wrong = 0
            waitUntil = System.currentTimeMillis() + 60_000
        }
        return right
    }

    /**
     * A forgotten PIN is taken off a day after asking, which the PIN screen says all along: enough
     * for a parent to notice, and entering the PIN calls it off.
     */
    fun forgotPin(now: Long = System.currentTimeMillis()) = update { if (it.hasPin && it.pinResetAt == null) it.copy(pinResetAt = now + PIN_RESET_AFTER) else it }

    fun removeForgottenPin(now: Long = System.currentTimeMillis()) {
        if ((_state.value.pinResetAt ?: return) <= now) setMainPin(null)
    }

    // ---------- Other devices (sync) ----------

    /** Another device's version of a profile, or its removal when [profile] is null. */
    fun applyRemote(id: String, profile: Profile?) {
        if (profile == null) return remove(id)
        if (profile.id != id || (id != MAIN && !ID.matches(id))) return
        update { s ->
            if (s.profiles.any { it.id == id }) s.copy(profiles = s.profiles.map { if (it.id == id) profile else it })
            else s.copy(profiles = s.profiles + profile)
        }
    }

    // ---------- Kids ----------

    /** Whether the profile in use may not open a title with this age rating. One without a rating may be opened. */
    fun blocks(rating: String?): Boolean = current.kids && (ageOf(rating) ?: 0) > current.maxAge

    private val AGES = mapOf(
        "G" to 0, "TV-G" to 0, "TV-Y" to 0, "U" to 0, "ALL" to 0, "TV-Y7" to 7, "TV-Y7-FV" to 7, "PG" to 10, "TV-PG" to 10, "UA" to 12,
        "PG-13" to 13, "TV-14" to 14, "R" to 17, "TV-MA" to 17, "NC-17" to 18, "A" to 18, "X" to 18, "XXX" to 18, "M" to 15, "R18" to 18, "RX" to 18,
    )

    /** The age a rating is for: "PG-13", "TV-MA", "16+", "UA 13+", "FSK 12". Null when it doesn't say. */
    fun ageOf(rating: String?): Int? {
        val text = rating?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
        return AGES[text] ?: AGES[text.replace(' ', '-')] ?: Regex("""\d{1,2}""").find(text)?.value?.toInt()?.takeIf { it <= 21 }
    }
}
