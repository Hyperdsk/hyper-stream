package com.lagradost.cloudstream4.desktop.plugins

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.Repository
import com.lagradost.cloudstream3.plugins.SitePlugin
import com.lagradost.cloudstream3.ui.settings.extensions.RepositoryData
import com.lagradost.cloudstream4.desktop.data.AppDirs
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.data.jsonFile
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

sealed interface PluginStatus {
    data object NotLoaded : PluginStatus
    data object Loading : PluginStatus
    /** [androidOnly] lists Android classes replaced by placeholders, usually a settings screen. */
    data class Loaded(val providers: List<String>, val androidOnly: List<String> = emptyList()) : PluginStatus
    data class Failed(val reason: String) : PluginStatus
}

data class RepositoryState(
    val data: RepositoryData,
    val repository: Repository? = null,
    val plugins: PersistentList<SitePlugin> = persistentListOf(),
    val loading: Boolean = false,
    val error: String? = null,
)

data class ExtensionsState(
    val repositories: PersistentList<RepositoryState> = persistentListOf(),
    val installed: PersistentList<InstalledPlugin> = persistentListOf(),
    /** Keyed by absolute .cs3 path. */
    val status: PersistentMap<String, PluginStatus> = persistentMapOf(),
    /** Bumped whenever the set of providers changes, so screens can refresh. */
    val providersVersion: Int = 0,
    val busy: PersistentList<String> = persistentListOf(),
    val message: String? = null,
)

/**
 * Owns repositories and installed extensions. Mirrors the Android app's PluginManager and
 * RepositoryManager, with data kept in JSON files instead of SharedPreferences.
 */
object ExtensionManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    private val reposFile = jsonFile<List<RepositoryData>>("repositories.json") { emptyList() }
    private val installedFile = jsonFile<List<InstalledPlugin>>("installed-extensions.json") { emptyList() }

    private val _state = MutableStateFlow(ExtensionsState())
    val state: StateFlow<ExtensionsState> = _state.asStateFlow()

    /**
     * Runs each provider's init, as APIHolder.initAll does, but outside the list's lock: an init
     * can be slow, and the screens read the list (to find a title's provider) meanwhile.
     */
    private fun initProviders() {
        val all = APIHolder.allProviders.withLock { APIHolder.allProviders.toList() }
        all.forEach { api -> runCatching { api.init() }.onFailure { System.err.println("Could not start ${api.name}: $it") } }
    }

    /** Providers that are usable right now, in a stable order: for a kids profile, those chosen for it. */
    fun providers(): List<MainAPI> =
        APIHolder.allProviders.filter { it.sourcePlugin != null && com.lagradost.cloudstream4.desktop.data.Profiles.current.allows(it.name) }.sortedBy { it.name.lowercase() }

    fun start() {
        // All off the UI thread: the first JSON read sets up the parser's Kotlin support, which
        // takes most of a second on slower TVs and held up the first screen
        scope.launch {
            // Before any extension loads, so ids they add are stored under the right keys
            com.lagradost.cloudstream4.desktop.LibrarySetup.init()
            // Before extensions load, so their sites are looked up the chosen way from the start
            com.lagradost.cloudstream4.desktop.SecureDns.start(scope)
            val savedRepos = reposFile.read()
            val savedInstalled = installedFile.read().let { list ->
                val moved = list.map { p -> p.copy(filePath = inExtensionsFolder(p.filePath)) }
                if (moved != list) installedFile.write(moved)
                moved
            }
            // Merged, so anything added while the files were being read stays
            _state.update {
                it.copy(
                    repositories = (savedRepos.map { r -> RepositoryState(r) } +
                        it.repositories.filter { r -> savedRepos.none { saved -> saved.url == r.data.url } }).toPersistentList(),
                    installed = (savedInstalled + it.installed.filter { p -> savedInstalled.none { saved -> saved.filePath == p.filePath } }).toPersistentList(),
                )
            }
            DemoProvider.setEnabled(SettingsStore.state.value.demoProvider)
            loadAllInstalled()
            // TVs are slow enough that doing this alongside the first screen held it up
            if (com.lagradost.cloudstream4.desktop.Platform.isTv) delay(TV_REFRESH_DELAY_MS)
            // Home's reload button may have done it during the wait
            if (refreshing == null) refreshAll()
        }
    }

    private const val TV_REFRESH_DELAY_MS = 15_000L

    @Volatile
    private var refreshing: Job? = null

    /**
     * Updates the installed extensions (unless turned off in Settings), then refreshes every other repository. Sites move and
     * change often, and an extension from before that shows nothing; screens that failed with the
     * old version load again once the new one is in. Does nothing while already refreshing.
     */
    @Synchronized
    fun refreshAll() {
        if (refreshing?.isActive == true) return
        refreshing = scope.launch {
            val used = _state.value.installed.map { it.repositoryUrl }.toSet()
            val (first, rest) = repositories().map { it.url }.partition { it in used }
            first.map { refreshRepository(it) }.joinAll()
            if (SettingsStore.state.value.autoUpdateExtensions) updateInstalled()
            rest.map { refreshRepository(it) }.joinAll()
        }
    }

    /** Loads repositories not loaded yet now, instead of after the installed extensions are updated: someone is looking at them. */
    fun loadPendingRepositories() =
        _state.value.repositories.filter { it.repository == null && !it.loading && it.error == null }.forEach { refreshRepository(it.data.url) }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    fun setDemoProvider(enabled: Boolean) {
        SettingsStore.update { it.copy(demoProvider = enabled) }
        if (DemoProvider.setEnabled(enabled)) providersChanged()
    }

    // ---------- Repositories ----------

    fun repositories(): List<RepositoryData> = _state.value.repositories.map { it.data }

    /**
     * Adds what the user typed: a repository, or a list of repositories such as CloudStream's
     * community list, in which case every repository in it is added.
     */
    fun addRepository(input: String) = scope.launch {
        if (input.isBlank()) return@launch
        val url = RepositoryClient.parseRepoUrl(input)
        if (url == null) {
            _state.update { it.copy(message = "That doesn't look like a repository link or code.") }
            return@launch
        }
        if (_state.value.repositories.any { it.data.url == url }) {
            _state.update { it.copy(message = "That repository is already added.") }
            return@launch
        }
        val json = runCatching { RepositoryClient.fetchJson(url) }.getOrElse { e ->
            _state.update { it.copy(message = "Could not read repository: ${e.message}") }
            return@launch
        }

        val list = RepositoryClient.repositoryList(json)
        if (list != null) {
            // Repositories over plain http need the user's yes, one at a time, as when typed in
            val insecure = list.filter { RepositoryClient.downgrades(url, it) }
            val added = addRepositoryList(list - insecure.toSet())
            val skipped = if (insecure.isEmpty()) "" else
                " ${insecure.size} use plain http, which isn't safe, and were left out; add one by itself to choose."
            _state.update {
                it.copy(message = "Added $added of ${list.size} repositories from this list.$skipped Open one to install extensions.")
            }
            return@launch
        }

        val repo = runCatching { jsonMapper.treeToValue(json, Repository::class.java) }
            .getOrElse { e ->
                _state.update { it.copy(message = "That link isn't an extension repository: ${e.message}") }
                return@launch
            }
        if (addRepositoryData(RepositoryData(repo.iconUrl, repo.name, url), repo)) {
            _state.update { it.copy(message = "Added ${repo.name}.") }
        }
    }

    /** Adds each repository in a list, reading its name first. Returns how many were added. */
    private suspend fun addRepositoryList(urls: List<String>): Int {
        val known = repositories().map { it.url }.toSet()
        val limit = Semaphore(6)
        return urls.filter { it !in known }.map { repoUrl ->
            scope.async {
                limit.withPermit {
                    val repo = try {
                        RepositoryClient.fetchRepository(repoUrl)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    } ?: return@withPermit false
                    addRepositoryData(RepositoryData(repo.iconUrl, repo.name, repoUrl), repo)
                }
            }
        }.awaitAll().count { it }
    }

    /**
     * Adds a repository without asking the user, the way the Android RepositoryManager does.
     * Extensions call this through RepositoryManager.addRepository. Returns false if it was already added.
     */
    suspend fun addRepositoryData(data: RepositoryData, known: Repository? = null): Boolean {
        val added = lock.withLock {
            val repos = reposFile.read()
            if (repos.any { it.url == data.url }) return@withLock false
            reposFile.write(repos + data)
            _state.update { s ->
                if (s.repositories.any { it.data.url == data.url }) s
                else s.copy(repositories = (s.repositories + RepositoryState(data, known)).toPersistentList())
            }
            true
        }
        if (added) refreshRepository(data.url)
        return added
    }

    /** Removes the repository and every extension that was installed from it. */
    fun removeRepository(url: String) = removeRepositories(setOf(url))

    fun removeRepositories(urls: Set<String>) = scope.launch {
        val toRemove = _state.value.installed.filter { it.repositoryUrl in urls }
        toRemove.forEach { uninstallNow(it) }
        lock.withLock { reposFile.write(reposFile.read().filterNot { it.url in urls }) }
        _state.update { s -> s.copy(repositories = s.repositories.removingAll { it.data.url in urls }) }
        // Its extensions are unloaded: screens showing their providers refresh, as after uninstall()
        if (toRemove.isNotEmpty()) providersChanged()
    }

    fun refreshRepository(url: String) = scope.launch {
        updateRepo(url) { it.copy(loading = true, error = null) }
        runCatching {
            val repo = RepositoryClient.fetchRepository(url)
            repo to RepositoryClient.fetchRepoPlugins(repo, url)
        }.onSuccess { (repo, plugins) ->
            updateRepo(url) {
                it.copy(
                    repository = repo,
                    plugins = plugins.sortedBy { p -> p.name.lowercase() }.toPersistentList(),
                    loading = false,
                )
            }
            fixStoredName(url, repo)
        }.onFailure { e ->
            updateRepo(url) { it.copy(loading = false, error = repositoryError(url, e)) }
        }
    }

    private fun repositoryError(url: String, e: Throwable): String = when (e) {
        is com.fasterxml.jackson.core.JsonProcessingException ->
            "${runCatching { java.net.URI(url).host }.getOrNull() ?: url} doesn't contain a valid extension repository file."
        else -> e.message ?: "Could not load repository"
    }

    /**
     * Repositories added while their site was unreachable are saved as "No name" (the Android
     * app and extensions such as MegaProvider do this). Once the repository loads, keep its real
     * name and icon.
     */
    private suspend fun fixStoredName(url: String, repo: Repository) {
        val stored = _state.value.repositories.firstOrNull { it.data.url == url }?.data ?: return
        if (stored.name.isNotBlank() && stored.name != "No name" && (stored.iconUrl != null || repo.iconUrl == null)) return
        val updated = stored.copy(
            name = stored.name.takeUnless { it.isBlank() || it == "No name" } ?: repo.name,
            iconUrl = stored.iconUrl ?: repo.iconUrl,
        )
        lock.withLock { reposFile.write(reposFile.read().map { if (it.url == url) updated else it }) }
        updateRepo(url) { it.copy(data = updated) }
    }

    private fun updateRepo(url: String, block: (RepositoryState) -> RepositoryState) = _state.update { s ->
        s.copy(repositories = s.repositories.map { if (it.data.url == url) block(it) else it }.toPersistentList())
    }

    // ---------- Installing ----------

    fun installedFor(repositoryUrl: String, plugin: SitePlugin): InstalledPlugin? =
        _state.value.installed.firstOrNull { it.repositoryUrl == repositoryUrl && it.internalName == plugin.internalName }

    fun install(repositoryUrl: String, plugin: SitePlugin) = scope.launch { installNow(repositoryUrl, plugin) }

    /** Adds the repository and installs one of its extensions. Null once it's installed, or why it couldn't be. */
    suspend fun installFrom(repositoryUrl: String, internalName: String): String? = scope.async {
        runCatching {
            val repo = RepositoryClient.fetchRepository(repositoryUrl)
            val plugin = RepositoryClient.fetchRepoPlugins(repo, repositoryUrl).firstOrNull { it.internalName == internalName }
                ?: return@async "Its repository doesn't have it any more."
            if (!installNow(repositoryUrl, plugin)) {
                val why = _state.value.message
                dismissMessage()
                return@async why ?: "Could not install ${plugin.name}."
            }
            // Kept, so the extension gets its updates
            addRepositoryData(RepositoryData(repo.iconUrl, repo.name, repositoryUrl), repo)
            (_state.value.status[pluginFile(repositoryUrl, internalName).absolutePath] as? PluginStatus.Failed)?.let { "It was installed, but doesn't work here: ${it.reason}" }
        }.getOrElse { if (it is CancellationException) throw it else repositoryError(repositoryUrl, it) }
    }.await()

    /**
     * Installs [plugin], or updates it. The new version is downloaded and checked before the
     * installed one is touched, so a failed download (no connection, a web page instead of the
     * file, a wrong hash) leaves the installed version loaded and working. True once installed.
     */
    private suspend fun installNow(repositoryUrl: String, plugin: SitePlugin): Boolean {
        busy(plugin.internalName, true)
        // The installed version while it is unloaded for the swap, to load again if the swap fails
        var unloaded: File? = null
        try {
            val file = pluginFile(repositoryUrl, plugin.internalName)
            if (RepositoryClient.downgrades(repositoryUrl, plugin.url)) {
                throw IOException("its download uses plain http, which isn't safe, though its repository uses https.")
            }
            // The same extension saved under an older folder name, replaced by this one once it's in place
            val previous = _state.value.installed.firstOrNull {
                it.repositoryUrl == repositoryUrl && it.internalName == plugin.internalName && it.filePath != file.absolutePath
            }
            val fetched = RepositoryClient.fetch(plugin.url, file, plugin.fileHash)
            try {
                withContext(Dispatchers.IO) {
                    val wasLoaded = PluginLoader.isLoaded(file)
                    PluginLoader.unload(file)
                    if (wasLoaded) unloaded = file
                    RepositoryClient.moveInto(fetched, file)
                }
            } finally {
                fetched.delete()
            }
            unloaded = null
            PluginLoader.clearCache(file)
            previous?.let { uninstallNow(it) }

            val installed = InstalledPlugin(
                internalName = plugin.internalName,
                name = plugin.name,
                version = plugin.version,
                url = plugin.url,
                repositoryUrl = repositoryUrl,
                iconUrl = plugin.iconUrl,
                language = plugin.language,
                tvTypes = plugin.tvTypes,
                filePath = file.absolutePath,
            )
            lock.withLock {
                val list = installedFile.read().filterNot { it.filePath == installed.filePath } + installed
                installedFile.write(list)
            }
            _state.update { s ->
                s.copy(installed = (s.installed.removingAll { it.filePath == installed.filePath } + installed).toPersistentList())
            }
            loadFile(file)
            (_state.value.status[file.absolutePath] as? PluginStatus.Loaded)?.let { ExtensionHealth.forget(it.providers) }
            initProviders()
            providersChanged()
            return true
        } catch (e: Throwable) {
            unloaded?.let { old ->
                if (old.exists() && !PluginLoader.isLoaded(old)) {
                    withContext(NonCancellable + Dispatchers.IO) { loadFile(old) }
                    initProviders()
                    providersChanged()
                }
            }
            if (e is CancellationException) throw e
            _state.update { it.copy(message = "Could not install ${plugin.name}: ${e.message}") }
            return false
        } finally {
            busy(plugin.internalName, false)
        }
    }

    fun uninstall(plugin: InstalledPlugin) = uninstall(listOf(plugin))

    /** Several at once: screens showing their providers refresh once, at the end. */
    fun uninstall(plugins: List<InstalledPlugin>) = scope.launch {
        plugins.forEach { uninstallNow(it) }
        providersChanged()
    }

    private suspend fun uninstallNow(plugin: InstalledPlugin) {
        val file = File(plugin.filePath)
        PluginLoader.unload(file)
        PluginLoader.clearCache(file)
        file.delete()
        lock.withLock { installedFile.write(installedFile.read().filterNot { it.filePath == plugin.filePath }) }
        _state.update { s ->
            s.copy(
                installed = s.installed.removingAll { it.filePath == plugin.filePath },
                status = s.status.removing(plugin.filePath),
            )
        }
    }

    /** Installs newer versions of every installed extension that its repository has updated. */
    fun updateAll() = scope.launch {
        val (count, failed) = updateInstalled()
        val message = when {
            failed > 0 -> "Updated $count extensions. $failed couldn't be updated and kept their current version; try again later."
            count == 0 -> "All extensions are up to date."
            else -> "Updated $count extensions."
        }
        _state.update { it.copy(message = message) }
    }

    /** One update run at a time: "Update all" during the automatic one would swap the same files. */
    private val updateLock = Mutex()

    /** Returns how many extensions were updated, and how many couldn't be. */
    private suspend fun updateInstalled(): Pair<Int, Int> = updateLock.withLock {
        var count = 0
        var failed = 0
        for (repo in _state.value.repositories) {
            for (installed in _state.value.installed.filter { it.repositoryUrl == repo.data.url }) {
                val latest = repo.plugins.firstOrNull { it.internalName == installed.internalName } ?: continue
                if (latest.version > installed.version) {
                    if (installNow(repo.data.url, latest)) count++ else failed++
                }
            }
        }
        count to failed
    }

    // ---------- Loading ----------

    /**
     * [path] as it is now that the data folder has moved (1.2.12 renamed CloudStream to
     * HyperStream): installed extensions are listed by absolute path, so after the move every one
     * pointed into a folder that no longer exists, and none loaded. Unchanged if it still exists.
     */
    internal fun inExtensionsFolder(path: String, extensions: File = AppDirs.extensions): String {
        if (File(path).exists()) return path
        val marker = "${File.separator}${extensions.name}${File.separator}"
        val inside = path.substringAfterLast(marker, "").takeIf { it.isNotEmpty() } ?: return path
        val moved = File(extensions, inside)
        return if (moved.exists()) moved.absolutePath else path
    }

    private fun loadAllInstalled() {
        val files = _state.value.installed.map { File(it.filePath) } + localFiles()
        files.filter { it.exists() }.forEach { loadFile(it) }
        initProviders()
        providersChanged()
    }

    /** .cs3 files dropped straight into the Extensions folder, like the Android app's local extensions. */
    private fun localFiles(): List<File> =
        AppDirs.extensions.listFiles { f -> f.isFile && f.extension == "cs3" }?.toList() ?: emptyList()

    fun reloadLocal() = scope.launch {
        localFiles().filterNot { PluginLoader.isLoaded(it) }.forEach { loadFile(it) }
        initProviders()
        providersChanged()
    }

    private fun loadFile(file: File) {
        setStatus(file, PluginStatus.Loading)
        val status = try {
            val plugin = PluginLoader.load(file)
            // Before its names are shown or used: a name another extension already has is made unique
            ProviderNames.makeUnique(plugin.instance.filename ?: file.absolutePath)
            PluginStatus.Loaded(plugin.providerNames, plugin.stubbed)
        } catch (e: Throwable) {
            System.err.println("Failed to load ${file.name}: ${e.message}")
            e.cause?.printStackTrace()
            PluginStatus.Failed(e.message ?: e.javaClass.simpleName)
        }
        setStatus(file, status)
    }

    private fun setStatus(file: File, status: PluginStatus) = _state.update {
        it.copy(status = (it.status + (file.absolutePath to status)).toPersistentMap())
    }

    internal fun providersChanged() = _state.update { it.copy(providersVersion = it.providersVersion + 1) }

    private fun busy(name: String, on: Boolean) = _state.update {
        it.copy(busy = if (on) it.busy.adding(name) else it.busy.removing(name))
    }

    /**
     * Where an extension from [repositoryUrl] is saved. [internalName] comes from the repository's
     * plugin list, so a name that would point anywhere but a file in the repository's own folder
     * ("../Other", "a/b", a drive letter) is refused: it could replace another repository's extension.
     */
    internal fun pluginFile(repositoryUrl: String, internalName: String): File {
        val folder = File(AppDirs.extensions, folderName(repositoryUrl))
        val file = File(folder, "$internalName.cs3")
        val plain = internalName.isNotBlank() && internalName.length <= 128 && !internalName.startsWith('.') &&
            internalName.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }
        if (!plain || file.canonicalFile.parentFile != folder.canonicalFile) {
            throw IOException("The repository lists an extension with an unsafe name: \"$internalName\".")
        }
        return file
    }

    /**
     * The folder a repository's extensions are saved in: readable, plus a hash of the whole url,
     * as the readable part is cut short and different urls could share it (a repository's
     * "builds" and "builds-pre" lists), and then each other's files.
     */
    internal fun folderName(repositoryUrl: String): String {
        val readable = repositoryUrl.removePrefix("https://").replace(Regex("[^A-Za-z0-9._-]"), "_").take(60)
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(repositoryUrl.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(12)
        return "${readable}_$hash"
    }
}
