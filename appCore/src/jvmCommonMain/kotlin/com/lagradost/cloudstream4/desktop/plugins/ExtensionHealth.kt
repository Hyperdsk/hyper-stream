package com.lagradost.cloudstream4.desktop.plugins

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.desktop.DesktopToasts
import com.lagradost.cloudstream4.desktop.data.jsonFile
import com.lagradost.cloudstream4.desktop.ui.isOffline
import com.lagradost.cloudstream4.desktop.ui.plainText
import com.lagradost.cloudstream4.desktop.ui.providerCall
import com.lagradost.cloudstream4.desktop.ui.userMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout

/** What an extension does for the app; [broken] is how it's said when that fails. */
enum class HealthPart(val broken: String) {
    Home("its Home page doesn't load"),
    Search("search doesn't work"),
    Open("titles don't open"),
}

data class PartHealth(
    /** How often in a row it failed. One title that doesn't open says little about the rest. */
    @JsonProperty("fails") val fails: Int = 0,
    @JsonProperty("problem") val problem: String? = null,
) {
    @get:JsonIgnore
    val broken: Boolean get() = fails >= ExtensionHealth.BROKEN_AFTER
}

enum class HealthLevel { Working, Partly, Broken }

data class ExtensionHealthState(
    /** By provider name. What isn't here hasn't been used or checked. */
    val parts: Map<String, Map<HealthPart, PartHealth>> = emptyMap(),
    val checking: Set<String> = emptySet(),
) {
    fun level(apiName: String): HealthLevel? {
        val known = parts[apiName]?.values?.takeIf { it.isNotEmpty() } ?: return null
        return when (known.count { it.broken }) {
            0 -> HealthLevel.Working
            known.size -> HealthLevel.Broken
            else -> HealthLevel.Partly
        }
    }

    fun brokenParts(apiName: String): List<HealthPart> = parts[apiName].orEmpty().filterValues { it.broken }.keys.sorted()
}

/**
 * Which extensions work: sites move and change, and an extension from before that shows nothing.
 * Noted as they're used, and tried out when asked ([check]). Only on this device.
 */
object ExtensionHealth {
    const val BROKEN_AFTER = 2
    private const val LIMIT_MS = 20_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val file = jsonFile<Map<String, Map<HealthPart, PartHealth>>>("extension-health.json") { emptyMap() }
    private val _state = MutableStateFlow(ExtensionHealthState(file.read()))
    val state: StateFlow<ExtensionHealthState> = _state.asStateFlow()

    private fun set(apiName: String, change: (Map<HealthPart, PartHealth>) -> Map<HealthPart, PartHealth>) {
        val before = _state.value.parts
        _state.update { it.copy(parts = it.parts + (apiName to change(it.parts[apiName].orEmpty()))) }
        if (_state.value.parts != before) file.writeSoon { _state.value.parts }
    }

    /** It was used, and worked ([failure] is null) or not. */
    fun used(apiName: String, part: HealthPart, failure: Throwable?) {
        if (failure == null) return set(apiName) { it + (part to PartHealth()) }
        // It never had that, a search for one: nothing is broken
        if (failure is NotImplementedError) return set(apiName) { it - part }
        scope.launch {
            // Without a connection nothing works, which isn't the extension's doing
            if (isOffline()) return@launch
            set(apiName) { it + (part to PartHealth((it[part]?.fails ?: 0) + 1, failure.userMessage())) }
        }
    }

    /** A new version is in: what the old one couldn't do says nothing about it. */
    fun forget(apiNames: Collection<String>) {
        _state.update { it.copy(parts = it.parts - apiNames.toSet()) }
        file.writeSoon { _state.value.parts }
    }

    fun check(apis: List<MainAPI> = ExtensionManager.providers()): Job = scope.launch {
        val todo = apis.filter { it.name !in _state.value.checking }
        if (todo.isEmpty()) return@launch
        if (isOffline()) return@launch DesktopToasts.show("There's no internet connection, so the extensions can't be checked.")
        val limit = Semaphore(4)
        _state.update { s -> s.copy(checking = s.checking + todo.map { it.name }) }
        todo.map { api ->
            launch {
                try {
                    limit.withPermit { val found = tryOut(api); set(api.name) { found } }
                } finally {
                    _state.update { it.copy(checking = it.checking - api.name) }
                }
            }
        }.joinAll()
    }

    /** Its Home page, a search for one of the titles there, and that title's page. */
    internal suspend fun tryOut(api: MainAPI): Map<HealthPart, PartHealth> {
        val parts = mutableMapOf<HealthPart, PartHealth>()
        fun broken(problem: String?) = PartHealth(BROKEN_AFTER, problem)
        suspend fun <T> ask(work: suspend () -> T): Result<T> = providerCall { withTimeout(LIMIT_MS) { work() } }

        var item: SearchResponse? = null
        if (api.hasMainPage) {
            var failure: Throwable? = null
            // The first row can be empty by itself
            for (page in api.mainPage.take(2)) {
                ask { api.getMainPage(1, MainPageRequest(page.name, page.data, page.horizontalImages)) }
                    .onSuccess { home -> item = home?.items.orEmpty().firstNotNullOfOrNull { it.list.firstOrNull() } }
                    .onFailure { failure = it }
                if (item != null) break
            }
            parts[HealthPart.Home] = if (item != null) PartHealth() else broken(failure?.userMessage() ?: "It shows nothing.")
        }

        // One of its own titles has to be there; any other may not be, so finding none then says nothing
        val name = item?.let { plainText(it.name) }
        val names = if (name == null) listOf("love") else listOf(name, name.split(' ').take(2).joinToString(" ")).distinct()
        var failure: Throwable? = null
        var results: List<SearchResponse> = emptyList()
        for (query in names) {
            ask { api.search(query, 1)?.items.orEmpty() }.onSuccess { results = it; failure = null }.onFailure { failure = it }
            if (results.isNotEmpty()) break
        }
        when {
            results.isNotEmpty() -> parts[HealthPart.Search] = PartHealth()
            failure is NotImplementedError -> Unit
            failure != null -> parts[HealthPart.Search] = broken(failure?.userMessage())
            name != null -> parts[HealthPart.Search] = broken("It doesn't find its own titles.")
        }

        (item ?: results.firstOrNull())?.let { title ->
            val page = ask { api.load(title.url) }
            parts[HealthPart.Open] = if (page.getOrNull() != null) PartHealth() else broken(page.exceptionOrNull()?.userMessage() ?: "It returned nothing.")
        }
        return parts
    }
}
