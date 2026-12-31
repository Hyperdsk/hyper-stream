package com.lagradost.cloudstream4.desktop.data

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class AppSettings(
    @JsonProperty("themeMode") val themeMode: CloudStreamThemeMode = CloudStreamThemeMode.Dark,
    @JsonProperty("primaryColor") val primaryColor: CloudStreamPrimaryColor = CloudStreamPrimaryColor.NORMAL,
    /** An accent picked with the color picker (ARGB), used instead of [primaryColor] when set. */
    @JsonProperty("customAccent") val customAccent: Long? = null,
    /** Provider name shown on the home screen. */
    @JsonProperty("homeProvider") val homeProvider: String? = null,
    /** Home's extension for each other profile. Saved under its older name. */
    @JsonProperty("sectionProviders") val profileProviders: Map<String, String> = emptyMap(),
    /** Highest quality picked automatically, in pixels of height. Null means best available. */
    @JsonProperty("preferredQuality") val preferredQuality: Int? = null,
    /** The only qualities to list and play, by [com.lagradost.cloudstream4.desktop.ui.SourcePreferences.QUALITIES] value. Empty means all. */
    @JsonProperty("sourceQualities") val sourceQualities: Set<Int> = emptySet(),
    /** Look for sources when a title opens, so its list is ready and Play starts sooner. */
    @JsonProperty("preloadSources") val preloadSources: Boolean = true,
    /** Extensions to open Discover's titles on first, in order. */
    @JsonProperty("favoriteExtensions") val favoriteExtensions: List<String> = emptyList(),
    /** Discover's titles open on the usual extension (see ExtensionChoice), not only on one that's picked. */
    @JsonProperty("openOnUsual") val openOnUsual: Boolean = true,
    /** Servers to try first, in order, matched against a source's provider or server name. */
    @JsonProperty("preferredSources") val preferredSources: List<String> = emptyList(),
    /** Servers to try only when nothing else is left. */
    @JsonProperty("avoidedSources") val avoidedSources: List<String> = emptyList(),
    /** "quality": best quality first, preferred servers break ties. "servers": preferred servers first. */
    @JsonProperty("sourceOrder") val sourceOrder: String = "quality",
    /** How the lists of sources are sorted: a [com.lagradost.cloudstream4.desktop.ui.SourceSort] id. */
    @JsonProperty("sourceSort") val sourceSort: String = "default",
    /** Don't start early with a source that misses the preferences; wait up to 30 s for one that matches. */
    @JsonProperty("waitForPreferred") val waitForPreferred: Boolean = true,
    @JsonProperty("autoPlayNext") val autoPlayNext: Boolean = true,
    /** Look up intro, recap and credit times online and show skip buttons, like the Android app. */
    @JsonProperty("skipButtons") val skipButtons: Boolean = true,
    /** Jump over intros and recaps without pressing the button. */
    @JsonProperty("autoSkipIntros") val autoSkipIntros: Boolean = false,
    /** The subtitle language picked last ("english"), shown by itself on the next video; null is off. */
    @JsonProperty("subtitleLanguage") val subtitleLanguage: String? = null,
    /** After a downloaded episode, download the next one (see SmartDownloads). */
    @JsonProperty("downloadNext") val downloadNext: Boolean = false,
    @JsonProperty("deleteWatchedDownloads") val deleteWatchedDownloads: Boolean = false,
    /** Languages downloads are saved with, by English name ("hindi"), or "all". No subtitle languages means none. See DownloadTracks. */
    @JsonProperty("downloadAudio") val downloadAudio: Set<String> = setOf("all"),
    @JsonProperty("downloadSubtitles") val downloadSubtitles: Set<String> = setOf("english"),
    /** Ask for each download's audio and subtitles instead. */
    @JsonProperty("askDownloadTracks") val askDownloadTracks: Boolean = false,
    /** Android: downloads wait while the connection is mobile data. */
    @JsonProperty("downloadOnWifiOnly") val downloadOnWifiOnly: Boolean = false,
    /** "Because you watched" rows on Home. */
    @JsonProperty("homeSuggestions") val homeSuggestions: Boolean = true,
    /** Notifications when a show being watched has a new episode. */
    @JsonProperty("newEpisodeAlerts") val newEpisodeAlerts: Boolean = true,
    /** Voices brought forward from music and effects. */
    @JsonProperty("clearDialogue") val clearDialogue: Boolean = false,
    /** Ask before the next episode after several played by themselves. */
    @JsonProperty("askStillWatching") val askStillWatching: Boolean = true,
    /** On a computer: minimizing the app while a video plays leaves it in the small window on top. */
    @JsonProperty("floatWhenMinimized") val floatWhenMinimized: Boolean = true,
    /** The size the small player over the app, and the small window on top of others, were given. 0 until then. */
    @JsonProperty("miniWidth") val miniWidth: Int = 0,
    @JsonProperty("floatWidth") val floatWidth: Int = 0,
    @JsonProperty("floatHeight") val floatHeight: Int = 0,
    /** The last subtitle language used, kept when subtitles are turned off, for showing them for a moment. */
    @JsonProperty("lastSubtitleLanguage") val lastSubtitleLanguage: String? = null,
    /** Subtitle size in percent, colour name, background ("outline", "box", "solid") and height above the bottom in percent. */
    @JsonProperty("subtitleSize") val subtitleSize: Int = 100,
    @JsonProperty("subtitleColor") val subtitleColor: String = "white",
    @JsonProperty("subtitleBackground") val subtitleBackground: String = "outline",
    @JsonProperty("subtitlePosition") val subtitlePosition: Int = 4,
    /** With subtitles off: show them for the part skipped back over, and while muted. */
    @JsonProperty("subtitlesWhenMissed") val subtitlesWhenMissed: Boolean = true,
    /** The audio language picked last ("hindi"), chosen by itself on videos that have it. */
    @JsonProperty("audioLanguage") val audioLanguage: String? = null,
    /** Start with the first source found instead of waiting for all of them. The rest load in the background. */
    @JsonProperty("playFirstSource") val playFirstSource: Boolean = false,
    @JsonProperty("seekSeconds") val seekSeconds: Int = 10,
    @JsonProperty("volume") val volume: Int = 100,
    /** Providers left out of the combined search. */
    @JsonProperty("searchExcluded") val searchExcluded: Set<String> = emptySet(),
    /** Media types search is limited to, by filter name ("Movies", "Anime"...). Empty searches everything. */
    @JsonProperty("searchTypes") val searchTypes: Set<String> = emptySet(),
    /** Built-in provider with open movies, for trying the app without extensions. */
    @JsonProperty("demoProvider") val demoProvider: Boolean = false,
    /** Install newer versions of installed extensions when the app starts and when Home is reloaded. */
    @JsonProperty("autoUpdateExtensions") val autoUpdateExtensions: Boolean = true,
    /** Where downloads are saved. Null means the platform default: ~/Movies/HyperStream (Videos on Windows and Linux), or Downloads/hyperstream on Android. */
    @JsonProperty("downloadFolder") val downloadFolder: String? = null,
    /** Connections per download for hosts that allow it, like Internet Download Manager. */
    @JsonProperty("downloadConnections") val downloadConnections: Int = 8,
    /** Connections used to stream one video, fetching ahead in parallel. 1 turns it off. */
    @JsonProperty("streamConnections") val streamConnections: Int = 16,
    /** Files downloading at the same time. The rest wait and start in order as others finish. */
    @JsonProperty("parallelDownloads") val parallelDownloads: Int = 2,
    /** How the picture fills the screen: a VideoFit name. Kept between videos, like the Android app's resize mode. */
    @JsonProperty("videoFit") val videoFit: String = "Fit",
    /** Touch screens: swipe up and down on the left of the player for brightness, on the right for volume. */
    @JsonProperty("swipeControls") val swipeControls: Boolean = true,
    /** The DNS over HTTPS resolver sites are looked up with (a SecureDns resolver name); null uses the network's DNS. */
    @JsonProperty("dnsOverHttps") val dnsOverHttps: String? = null,
    /** Look for a new release on GitHub, and ask about it when one is found. */
    @JsonProperty("checkForUpdates") val checkForUpdates: Boolean = true,
    /** When the last successful update check happened, so automatic checks don't run too often. */
    @JsonProperty("lastUpdateCheckAt") val lastUpdateCheckAt: Long = 0,
)

object SettingsStore {
    private val file = jsonFile<AppSettings>("settings.json") { AppSettings() }
    private val _state = MutableStateFlow(file.read())
    val state: StateFlow<AppSettings> = _state.asStateFlow()

    fun update(block: (AppSettings) -> AppSettings) {
        _state.update(block)
        file.writeLatest { _state.value }
    }
}
