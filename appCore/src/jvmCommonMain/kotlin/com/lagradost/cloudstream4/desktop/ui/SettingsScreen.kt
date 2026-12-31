package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.ui.graphics.toArgb

import androidx.compose.ui.graphics.Color

import androidx.compose.ui.graphics.Brush

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.IconButton
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import com.lagradost.cloudstream4.desktop.sync.SyncManager
import com.lagradost.cloudstream4.desktop.update.UpdateChecker
import com.lagradost.cloudstream4.desktop.update.UpdateState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.DesktopToasts
import com.lagradost.cloudstream4.desktop.data.AppDirs
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.ExtensionChoice
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.meta.Tmdb
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.download.DownloadTracks
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import com.lagradost.cloudstream4.theme.isLight
import com.lagradost.cloudstream4.desktop.Platform
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

/** A category on the Settings page, with a page of its own. */
enum class SettingsPage(val title: String) {
    Sync("Sync"),
    Profiles("Profiles"),
    Appearance("Appearance"),
    Player("Player"),
    Subtitles("Subtitles"),
    Sources("Sources & quality"),
    Downloads("Downloads"),
    Alerts("Notifications"),
    Trackers("Trackers"),
    Extensions("Extensions"),
    Network("Network"),
    Data("History & data"),
    Updates("Updates & about"),
}

/** Settings' first page: the categories, grouped, each opening its own page. */
@Composable
fun SettingsScreen(playerAvailable: Boolean) {
    val nav = LocalNavigator.current
    val sync by SyncManager.ui.collectAsState()
    val extensions by ExtensionManager.state.collectAsState()
    val update by UpdateChecker.state.collectAsState()

    // Remotes: back from a category, the remote is on the row that opened it
    var opened by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    val openedRow = remember { FocusRequester() }

    @Composable
    fun Row(page: SettingsPage, icon: ImageVector, summary: String, attention: Boolean = false) =
        CategoryRow(page.title, summary, icon, attention, if (page == opened) Modifier.focusRequester(openedRow) else Modifier) {
            opened = page
            nav.open(Route.SettingsDetail(page))
        }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = appLayout.gutter, end = appLayout.gutter, bottom = 24.dp)
            .focusRestorer(if (opened != null) openedRow else FocusRequester.Default).focusGroup(),
    ) {
        LargeTitle("Settings", inset = false)
        Group {
            val waiting = sync.signedIn && (sync.askMerge || sync.suggestedRepositories.isNotEmpty())
            Row(
                SettingsPage.Sync, Icons.Default.Sync,
                when {
                    waiting -> "Waiting for your choice"
                    sync.signedIn -> "Signed in as ${sync.email}"
                    else -> "Not signed in"
                },
                attention = waiting,
            )
            val profiles by com.lagradost.cloudstream4.desktop.data.Profiles.state.collectAsState()
            Row(SettingsPage.Profiles, Icons.Default.People, if (profiles.profiles.size > 1) profiles.profiles.joinToString(", ") { it.name } else "A library for each person, and one for kids")
            Row(SettingsPage.Appearance, Icons.Default.Palette, "Theme, accent color, and suggestions on Home")
        }
        Group {
            Row(
                SettingsPage.Player, Icons.Default.PlayCircle,
                if (playerAvailable) "Next episode, seek step, skipping intros" else "The video player could not start",
                attention = !playerAvailable,
            )
            Row(SettingsPage.Subtitles, Icons.Default.Subtitles, "Size, color, and showing them when you missed a line")
            Row(SettingsPage.Sources, Icons.Default.HighQuality, "Which quality and servers play first")
            Row(SettingsPage.Alerts, Icons.Default.Notifications, "New episodes of shows you're watching")
            if (com.lagradost.cloudstream4.desktop.trackers.Trackers.anyAvailable) {
                val trackers by com.lagradost.cloudstream4.desktop.trackers.Trackers.ui.collectAsState()
                Row(SettingsPage.Trackers, Icons.Default.Checklist, trackers.connected.keys.joinToString(", ").ifEmpty { "Keep Trakt, AniList or MyAnimeList up to date" }, attention = trackers.errors.isNotEmpty())
            }
            Row(SettingsPage.Downloads, Icons.Default.Download, "Folder, languages, next episodes, and how many at once")
        }
        Group {
            Row(
                SettingsPage.Extensions, Icons.Default.Extension,
                "${extensions.repositories.size} repositories · ${extensions.installed.size} installed",
            )
            Row(SettingsPage.Network, Icons.Default.Language, "Connections and secure DNS")
        }
        Group {
            Row(SettingsPage.Data, Icons.Default.History, "Watch history and the app's files")
            val available = (update as? UpdateState.Available)?.release?.version
            Row(
                SettingsPage.Updates, Icons.Default.Info,
                if (available != null) "Version $available is available" else "Version ${UpdateChecker.currentVersion}",
                attention = available != null,
            )
        }
    }
}

/** One category's options. */
@Composable
fun SettingsDetailScreen(page: SettingsPage, playerAvailable: Boolean) {
    val nav = LocalNavigator.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = appLayout.gutter, end = appLayout.gutter, bottom = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Remotes have Back, and start on the page's first option instead
            if (!Platform.isTv) {
                IconButton(onClick = { nav.back() }, Modifier.offset(x = (-12).dp).padding(top = if (appLayout.compact) 4.dp else 16.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to Settings")
                }
            }
            LargeTitle(page.title, Modifier.weight(1f).offset(x = if (Platform.isTv) 0.dp else (-8).dp), inset = false)
        }
        when (page) {
            SettingsPage.Sync -> SyncSettings()
            SettingsPage.Profiles -> ProfileSettings()
            SettingsPage.Appearance -> AppearanceSettings()
            SettingsPage.Player -> PlayerSettings(playerAvailable)
            SettingsPage.Subtitles -> SubtitleSettings()
            SettingsPage.Sources -> SourceSettings()
            SettingsPage.Alerts -> AlertSettings()
            SettingsPage.Trackers -> TrackerSettings()
            SettingsPage.Downloads -> DownloadSettings()
            SettingsPage.Extensions -> ExtensionSettings()
            SettingsPage.Network -> NetworkSettings()
            SettingsPage.Data -> DataSettings()
            SettingsPage.Updates -> {
                UpdateSettings()
                AboutSettings(playerAvailable)
            }
        }
    }
}

/** Rows that belong together, on one rounded card. */
@Composable
private fun Group(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
    ) { content() }
}

@Composable
private fun CategoryRow(title: String, summary: String, icon: ImageVector, attention: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth()
            .clickable(indication = tvIndication ?: LocalIndication.current, interactionSource = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.secondary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = if (attention) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (attention) FontWeight.Bold else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSettings() {
    val settings by SettingsStore.state.collectAsState()
    Label("Theme")
    // Dark themes, then light ones; "System" (follows the device) goes with the dark ones
    val themes = CloudStreamThemeMode.entries.filter { it != CloudStreamThemeMode.Dynamic }
    listOf("Dark" to themes.filter { it.isLight != true }, "Light" to themes.filter { it.isLight == true }).forEach { (group, modes) ->
        Text(group, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
        FlowRow(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            modes.forEach { mode ->
                FilterChip(
                    selected = settings.themeMode == mode,
                    onClick = { SettingsStore.update { it.copy(themeMode = mode) } },
                    label = { Text(if (mode == CloudStreamThemeMode.FollowSystem) "System" else mode.name.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")) },
                )
            }
        }
    }
    Label("Accent color")
    var picking by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CloudStreamPrimaryColor.entries.forEach { color ->
            val selected = settings.customAccent == null && settings.primaryColor == color
            Box(
                // 40 points: big enough to tap, and named for screen readers
                Modifier.size(40.dp)
                    .background(color.swatch, CircleShape)
                    .border(if (selected) 3.dp else 0.dp, MaterialTheme.colorScheme.onBackground, CircleShape)
                    .clip(CircleShape)
                    .clickable(indication = tvIndication ?: androidx.compose.foundation.LocalIndication.current, interactionSource = null) {
                        SettingsStore.update { it.copy(primaryColor = color, customAccent = null) }
                        picking = false
                    }
                    .semantics {
                        contentDescription = color.name.lowercase().replaceFirstChar { it.uppercase() } + " accent"
                        this.selected = selected
                    }
            )
        }
        // Any other color, from the picker
        val custom = settings.customAccent != null
        Box(
            Modifier.size(40.dp)
                .background(Brush.sweepGradient((0..6).map { Color.hsv(it * 60f % 360f, 0.85f, 1f) }), CircleShape)
                .border(if (custom) 3.dp else 0.dp, MaterialTheme.colorScheme.onBackground, CircleShape)
                .clip(CircleShape)
                .clickable(indication = tvIndication ?: androidx.compose.foundation.LocalIndication.current, interactionSource = null) { picking = !picking }
                .semantics {
                    contentDescription = "Custom accent color"
                    this.selected = custom
                },
            contentAlignment = Alignment.Center,
        ) {
            if (custom) Box(Modifier.size(18.dp).background(Color(settings.customAccent!!), CircleShape))
        }
    }
    if (picking) {
        ColorPicker(settings.customAccent?.let { Color(it) } ?: MaterialTheme.colorScheme.primary) { c ->
            SettingsStore.update { it.copy(customAccent = c.toArgb().toLong() and 0xFFFFFFFFL) }
        }
    }
    Label("Home")
    Toggle("Suggest titles like the ones I watched", settings.homeSuggestions) { v -> SettingsStore.update { it.copy(homeSuggestions = v) } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerSettings(playerAvailable: Boolean) {
    val settings by SettingsStore.state.collectAsState()
    if (!playerAvailable) {
        Text(
            "The video player could not start. $PLAYER_FAILED",
            color = MaterialTheme.colorScheme.error,
        )
    }
    Toggle("Play next episode automatically", settings.autoPlayNext) { v -> SettingsStore.update { it.copy(autoPlayNext = v) } }
    Toggle("Ask if I'm still watching after 3 episodes in a row", settings.askStillWatching) { v -> SettingsStore.update { it.copy(askStillWatching = v) } }
    Toggle("Clearer dialogue", settings.clearDialogue) { v -> SettingsStore.update { it.copy(clearDialogue = v) } }
    if (Platform.isTouch) {
        Toggle("Swipe for brightness (left) and volume (right)", settings.swipeControls) { v -> SettingsStore.update { it.copy(swipeControls = v) } }
    }
    if (!Platform.isTouch && !Platform.isTv) {
        Toggle("Keep the video in a small window when I minimize the app", settings.floatWhenMinimized) { v -> SettingsStore.update { it.copy(floatWhenMinimized = v) } }
    }
    Label("Seek step")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(5, 10, 15, 30).forEach { s ->
            FilterChip(
                selected = settings.seekSeconds == s,
                onClick = { SettingsStore.update { it.copy(seekSeconds = s) } },
                label = { Text("${s}s") },
            )
        }
    }
    Toggle("Show skip intro buttons", settings.skipButtons) { v -> SettingsStore.update { it.copy(skipButtons = v) } }
    Toggle("Skip intros and recaps automatically", settings.autoSkipIntros && settings.skipButtons) { v ->
        SettingsStore.update { it.copy(autoSkipIntros = v, skipButtons = it.skipButtons || v) }
    }
    Text(
        "Intro, recap and credit times come from AniSkip, TheIntroDB and IntroDB, the same sources as the Android app. " +
            "Not every episode has them. " + when {
                com.lagradost.cloudstream4.desktop.Platform.isTv -> "Press OK while the Skip button shows."
                com.lagradost.cloudstream4.desktop.Platform.isTouch -> "Tap the Skip button when it shows."
                else -> "Press S in the player to skip."
            },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun AlertSettings() {
    val settings by SettingsStore.state.collectAsState()
    Toggle("Tell me about new episodes", settings.newEpisodeAlerts) { v -> SettingsStore.update { it.copy(newEpisodeAlerts = v) } }
    Text(
        "For shows in Watching or Completed, and ones you watched in the last three months. Moving a show to On hold or Dropped stops it. " + when {
            Platform.isTv -> "They show up in the Library and in Up Next."
            Platform.isTouch -> "With the app closed, this goes by announced release dates; with it open, the extensions are checked every few hours."
            else -> "Checked every few hours while Hyper Stream is open."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SubtitleSettings() {
    val settings by SettingsStore.state.collectAsState()
    SubtitlePreview()
    SubtitleLook(MaterialTheme.colorScheme.onSurface)
    Label("When subtitles are off")
    Toggle("Show them when I skip back or mute", settings.subtitlesWhenMissed) { v -> SettingsStore.update { it.copy(subtitlesWhenMissed = v) } }
    Text(
        "Skipping back up to 30 seconds shows subtitles until the video is where it was, for a line you missed.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceSettings() {
    val settings by SettingsStore.state.collectAsState()
    Label("Only these qualities")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(settings.sourceQualities.isEmpty(), onClick = { SettingsStore.update { it.copy(sourceQualities = emptySet()) } }, label = { Text("All") })
        SourcePreferences.QUALITIES.forEach { (q, label) ->
            FilterChip(
                selected = q in settings.sourceQualities,
                onClick = {
                    SettingsStore.update { s ->
                        val chosen = if (q in s.sourceQualities) s.sourceQualities - q else s.sourceQualities + q
                        s.copy(sourceQualities = chosen.toSortedSet())
                    }
                },
                label = { Text(label) },
            )
        }
    }
    Text(
        "Sources in other qualities, or of unknown quality, are left out. They're used only when a title has nothing in these.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Label("When a title opens")
    Toggle("Find its sources right away", settings.preloadSources) { v -> SettingsStore.update { it.copy(preloadSources = v) } }
    Text(
        "The list is ready beside Play, and videos start sooner.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Label("Open titles from Discover on")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(settings.openOnUsual, onClick = { SettingsStore.update { it.copy(openOnUsual = true) } }, label = { Text("My usual extension") })
        FilterChip(!settings.openOnUsual, onClick = { SettingsStore.update { it.copy(openOnUsual = false) } }, label = { Text("Only the one I pick") })
    }
    Text(
        "The usual one is where you watched the title before, then your favorites, then the one you used last. You can always pick another on the title's page.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Label("Favorite extensions")
    if (settings.favoriteExtensions.isEmpty()) {
        Text(
            "Star an extension on a Discover title's page, and other titles open there first.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    settings.favoriteExtensions.forEachIndexed { i, name ->
        ServerRow("${i + 1}. $name", "Favorite", canMoveUp = i > 0, onMoveUp = { ExtensionChoice.moveUp(name) }) { ExtensionChoice.toggleFavorite(name) }
    }
    Label("Play first")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(null to "Highest (4K first)", 1080 to "1080p", 720 to "720p", 480 to "480p", 360 to "360p").forEach { (q, label) ->
            FilterChip(
                selected = settings.preferredQuality == q,
                onClick = { SettingsStore.update { it.copy(preferredQuality = q) } },
                label = { Text(label) },
            )
        }
    }
    Text(
        "A chosen quality plays first, then the nearest lower one, then higher ones.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Label("Order sources by")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("quality" to "Quality, then my servers", "servers" to "My servers, then quality").forEach { (v, label) ->
            FilterChip(
                selected = settings.sourceOrder == v,
                onClick = { SettingsStore.update { it.copy(sourceOrder = v) } },
                label = { Text(label) },
            )
        }
    }
    Label("When a video opens")
    Toggle("Start playing as soon as a source is found", settings.playFirstSource) { v -> SettingsStore.update { it.copy(playFirstSource = v) } }
    Text(
        "Other sources keep loading in the background and appear under Sources. When off, the player waits for all sources, or up to 8 seconds.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Toggle("Wait for a source that matches these", settings.waitForPreferred) { v -> SettingsStore.update { it.copy(waitForPreferred = v) } }
    Text(
        "Instead of starting with the first source found, wait up to 30 seconds for one of your servers or the quality above.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Label("My servers")
    if (settings.preferredSources.isEmpty() && settings.avoidedSources.isEmpty()) {
        Text(
            "Star a server in the player's Sources panel to try it first, or block one to try it last.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    settings.preferredSources.forEachIndexed { i, name ->
        ServerRow("${i + 1}. $name", "Preferred", canMoveUp = i > 0, onMoveUp = { SourcePreferences.moveUp(name) }) {
            SourcePreferences.togglePreferred(name)
        }
    }
    settings.avoidedSources.forEach { name ->
        ServerRow(name, "Avoided", canMoveUp = false, onMoveUp = {}) { SourcePreferences.toggleAvoided(name) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadSettings() {
    val settings by SettingsStore.state.collectAsState()
    // Re-read the folder when Android's access to Downloads is granted or taken away
    val storageRevision by Platform.storageRevision.collectAsState()
    val folder = remember(storageRevision, settings.downloadFolder) { DownloadManager.folder }
    Text(folder.path, style = MaterialTheme.typography.bodyMedium)
    if (Platform.downloadFolderNeedsAccess) {
        Text(
            "Allow access to files to save downloads in the Downloads folder. Until then they stay in Hyper Stream's own storage.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
        val folderScope = rememberCoroutineScope()
        if (Platform.downloadFolderNeedsAccess) {
            OutlinedButton(onClick = {
                if (Platform.requestDownloadFolderAccess()) DesktopToasts.show("Allow access to files, then come back to Settings.")
            }) { Text("Allow access") }
        }
        OutlinedButton(onClick = {
            folderScope.launch {
                Platform.chooseFolder("Choose a download folder")?.let { dir ->
                    SettingsStore.update { it.copy(downloadFolder = dir.path) }
                    DesktopToasts.show("New downloads go to ${dir.path}.")
                }
            }
        }) { Text("Change folder") }
        if (settings.downloadFolder != null) {
            OutlinedButton(onClick = { SettingsStore.update { it.copy(downloadFolder = null) } }) { Text("Use the default folder") }
        }
    }
    Label("Audio and subtitles")
    Toggle("Ask for every download", settings.askDownloadTracks) { v -> SettingsStore.update { it.copy(askDownloadTracks = v) } }
    LanguageChoice("Audio", settings.downloadAudio, canBeNone = false) { v -> SettingsStore.update { it.copy(downloadAudio = v) } }
    LanguageChoice("Subtitles", settings.downloadSubtitles, canBeNone = true) { v -> SettingsStore.update { it.copy(downloadSubtitles = v) } }
    Text(
        "Streams are saved as one video with these inside. If a video has none of the audio you picked, its usual one is saved. " +
            "Each extra audio language makes the download a little larger.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
    Label("As you watch")
    Toggle("Download the next episode", settings.downloadNext) { v -> SettingsStore.update { it.copy(downloadNext = v) } }
    Toggle("Delete downloads I've watched", settings.deleteWatchedDownloads) { v -> SettingsStore.update { it.copy(deleteWatchedDownloads = v) } }
    Text(
        "The next episode is fetched when you finish one you downloaded. Watched ones are deleted after you close them; anything watched before you turn this on stays.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (Platform.isTouch) {
        Toggle("Download on Wi-Fi only", settings.downloadOnWifiOnly) { v ->
            SettingsStore.update { it.copy(downloadOnWifiOnly = v) }
            DownloadManager.wifiOnlyChanged()
        }
    }
    Label("Downloads at the same time")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(1, 2, 3, 4).forEach { n ->
            FilterChip(
                selected = settings.parallelDownloads == n,
                onClick = {
                    SettingsStore.update { it.copy(parallelDownloads = n) }
                    DownloadManager.limitChanged()
                },
                label = { Text("$n") },
            )
        }
    }
    Text(
        "Other downloads wait and start one by one as these finish.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
    Label("Connections per download")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(1, 4, 8, 16).forEach { n ->
            FilterChip(
                selected = settings.downloadConnections == n,
                onClick = { SettingsStore.update { it.copy(downloadConnections = n) } },
                label = { Text(if (n == 1) "1 (off)" else "$n") },
            )
        }
    }
    Text(
        "Downloads a file in parts over several connections at once, when the host allows it. " +
            "Some hosts limit connections, so lower this if downloads fail.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
    Text(
        "Finished downloads stay where they are when you change the folder. Move them from the Downloads screen.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtensionSettings() {
    val settings by SettingsStore.state.collectAsState()
    val nav = LocalNavigator.current
    val extensions by ExtensionManager.state.collectAsState()
    // Phones and TVs have no Extensions tab: this is their way there
    Group {
        CategoryRow(
            "Manage extensions", "${extensions.repositories.size} repositories · ${extensions.installed.size} installed",
            Icons.Default.Extension, attention = false,
        ) { nav.stack.add(Route.Extensions) }
    }
    Toggle("Update extensions automatically", settings.autoUpdateExtensions) { v -> SettingsStore.update { it.copy(autoUpdateExtensions = v) } }
    Text(
        "Installs new versions when the app starts and when you reload Home. When off, update them from the Extensions screen.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Toggle("Show demo provider with open movies", settings.demoProvider) { v -> ExtensionManager.setDemoProvider(v) }
    Text(
        "Adds Big Buck Bunny, Tears of Steel and Apple's test stream, so you can try the app without third-party extensions.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NetworkSettings() {
    val settings by SettingsStore.state.collectAsState()
    Label("Streaming connections")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(1, 4, 8, 16).forEach { n ->
            FilterChip(
                selected = settings.streamConnections == n,
                onClick = { SettingsStore.update { it.copy(streamConnections = n) } },
                label = { Text(if (n == 1) "1 (off)" else "$n") },
            )
        }
    }
    Text(
        "Fetches the video ahead over several connections at once, like downloads, so playback isn't held back " +
            "by one slow connection. Lower this if a host refuses or playback stalls.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Label("DNS over HTTPS")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = com.lagradost.cloudstream4.desktop.SecureDns.resolver(settings.dnsOverHttps) == null,
            onClick = { SettingsStore.update { it.copy(dnsOverHttps = null) } },
            label = { Text("Off") },
        )
        com.lagradost.cloudstream4.desktop.SecureDns.resolvers.forEach { r ->
            FilterChip(
                selected = settings.dnsOverHttps == r.name,
                onClick = { SettingsStore.update { it.copy(dnsOverHttps = r.name) } },
                label = { Text(r.name) },
            )
        }
    }
    Text(
        "Looks up extension sites through an encrypted resolver, for sites your internet provider blocks. " +
            "Restart Hyper Stream after changing it so every part of the app uses it.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DataSettings() {
    var confirmClear by remember { mutableStateOf(false) }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear watch history?") },
            text = { Text("Progress, Continue watching and your stats are removed. Bookmarks stay.") },
            confirmButton = { TextButton(onClick = { LibraryStore.clearHistory(); confirmClear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (Platform.canOpenFolders) OutlinedButton(onClick = { Platform.openFolder(AppDirs.root) }) { Text("Open data folder") }
        OutlinedButton(onClick = { confirmClear = true }) { Text("Clear watch history") }
    }
    Text(AppDirs.root.absolutePath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutSettings(playerAvailable: Boolean) {
    Section("About")
    Text(
        "Hyper Stream for Mac, Windows, Linux, Android and Android TV, built on CloudStream's open-source library. " +
            "Extensions are third-party and Hyper Stream does not host any content. Licensed under GPL-3.0.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        "${Platform.description} · ${if (playerAvailable) "Player ready" else "No video player"}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
    if (!Platform.isTouch && !Platform.isTv) Text(
        "Videos play with mpv and FFmpeg, both under the LGPL. Their licenses are in the app's folder; their source is at mpv.io and ffmpeg.org.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
    if (Tmdb.available) {
        androidx.compose.foundation.Image(TmdbLogo, "TMDB", Modifier.padding(top = 18.dp))
        Text(
            Tmdb.NOTICE,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.size(24.dp))
    // Secondary: a lighter tint of the accent, readable as text on dark backgrounds
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.secondary)
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
}

@Composable
private fun Label(text: String) =
    Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 22.dp, bottom = 8.dp))

@Composable
private fun Toggle(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onChange(!checked) }.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** The languages to save downloads with: their names, and a menu that stays open to tick several. */
@Composable
private fun LanguageChoice(title: String, picked: Set<String>, canBeNone: Boolean, onChange: (Set<String>) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val all = DownloadTracks.ALL in picked
    val names = DownloadTracks.LANGUAGES.filter { it.lowercase() in picked }
    val summary = when {
        all -> "All languages"
        names.isEmpty() -> "None"
        else -> names.take(2).joinToString(", ") + if (names.size > 2) " +${names.size - 2}" else ""
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Box {
            OutlinedButton(onClick = { open = true }) { Text(summary) }
            DropdownMenu(open, onDismissRequest = { open = false }) {
                @Composable
                fun Item(label: String, ticked: Boolean, result: Set<String>) = DropdownMenuItem(
                    text = { Text(label) },
                    leadingIcon = { Checkbox(ticked, onCheckedChange = null) },
                    onClick = { onChange(result) },
                )
                Item("All languages", all, setOf(DownloadTracks.ALL))
                if (canBeNone) Item("None", picked.isEmpty(), emptySet())
                DownloadTracks.LANGUAGES.forEach { label ->
                    val id = label.lowercase()
                    val rest = picked - DownloadTracks.ALL
                    val result = if (id in rest) rest - id else rest + id
                    // Audio with nothing ticked would be a silent video: back to all of them
                    Item(label, id in rest, if (result.isEmpty() && !canBeNone) setOf(DownloadTracks.ALL) else result)
                }
            }
        }
    }
}

@Composable
private fun ServerRow(name: String, kind: String, canMoveUp: Boolean, onMoveUp: () -> Unit, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f))
        Text(kind, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.material3.IconButton(onClick = onMoveUp, enabled = canMoveUp) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.KeyboardArrowUp, "Move up")
        }
        androidx.compose.material3.IconButton(onClick = onRemove) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.Close, "Remove")
        }
    }
}
