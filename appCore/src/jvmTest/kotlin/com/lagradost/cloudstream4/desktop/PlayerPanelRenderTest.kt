package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.download.SavedLink
import com.lagradost.cloudstream4.desktop.ui.DownloadPickerDialog
import com.lagradost.cloudstream4.desktop.ui.DownloadPickerState
import com.lagradost.cloudstream4.desktop.ui.SeasonDownloadDialog
import com.lagradost.cloudstream4.desktop.ui.PanelTab
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.PlayerModel
import com.lagradost.cloudstream4.desktop.ui.PlayerPanel
import com.lagradost.cloudstream4.desktop.ui.PlayerUiState
import com.lagradost.cloudstream4.theme.CloudStreamTheme
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test

/** Renders the player's source panel to a PNG for a visual check. Runs only when CS_RENDER_DIR is set. */
class PlayerPanelRenderTest {
    @Test
    fun rendersSourcesPanel() = runBlocking {
        val dir = System.getenv("CS_RENDER_DIR")?.let(::File) ?: return@runBlocking
        val names = listOf(
            "GDFlix[Direct] Street-Fighter.2026.720p.HEVC.HDTS.Hindi-Telugu.CLEAN-English.ORG.x265-MoviesDrives.BID.mkv[765.74MB | Views : 0]" to 720,
            "GDFlix[Direct] Street-Fighter.2026.1080p.HEVC.HDTS.Hindi-Telugu.CLEAN-English.ORG.x265-MoviesDrives.BID.mkv[1.71GB | Views : 0]" to 1080,
            "Hub-Cloud[FSLv2 Server] Street-Fighter.2026.1080p.HDTS.Hindi-Telugu.CLEAN-English.ORG.x264-MoviesDrives.BID.mkv[2.51 GB]" to 1080,
            "Hub-Cloud[FSL Server] Street-Fighter.2026.1080p.HDTS.Hindi-Telugu.CLEAN-English.ORG.x264-MoviesDrives.BID.mkv[2.51 GB]" to 1080,
            "Hub-Cloud[FSL Server] Street-Fighter.2026.HQ.1080p.HDTS.Hindi-Telugu.CLEAN-English.ORG.x264-MoviesDrives.BID.mkv[15.22 GB]" to 1080,
            "Hub-Cloud[Pixeldrain] Street-Fighter.2026.1080p.HDTS.Hindi-Telugu.CLEAN-English.ORG.x264-MoviesDrives.BID.mkv[2.51 GB]" to 1080,
            "Hub-Cloud[FSL Server] Street-Fighter.2026.720p.HEVC.HDTS.Hindi-Telugu.CLEAN-English.ORG.x265-MoviesDrives.BID.mkv[765.74 MB]" to 720,
            "Hub-Cloud[FSLv2 Server] Street-Fighter.2026.720p.HDTS.Hindi-Telugu.CLEAN-English.ORG.x264-MoviesDrives.BID.mkv[1.18 GB]" to 720,
            "Vidplay" to 1080,
            "StreamWish 480p" to 480,
        )
        val links = names.map { (n, q) -> newExtractorLink(n.substringBefore('['), n, "https://example.com/v.mkv", ExtractorLinkType.VIDEO) { quality = q } }
        val ui = PlayerUiState(index = 0, links = links.toPersistentList(), loadingLinks = true, current = 2, failed = persistentSetOf(1))
        val model = PlayerModel(PlayRequest("none", "u", "Street Fighter", null, null, listOf(PlayableEpisode("d", null, null, null)), 0), null)
        val scene = ImageComposeScene(1400, 900, Density(1.5f)) {
            CloudStreamTheme(mode = CloudStreamThemeMode.Dark) {
                Box(Modifier.fillMaxSize().background(Color(0xFF3A5A50))) {
                    PlayerPanel(PanelTab.Sources, {}, ui, PlaybackState(), model, {})
                }
            }
        }
        repeat(3) { scene.render() }
        dir.mkdirs()
        File(dir, "sources-panel.png").writeBytes(scene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()

        val subs = listOf("English", "Hindi", "Urdu").map { com.lagradost.cloudstream3.newSubtitleFile(it, "https://subs.example.com/$it.vtt") }
        val ready = com.lagradost.cloudstream4.desktop.ui.SubtitleLoad.Ready(File("x.vtt"))
        val shown = com.lagradost.cloudstream4.desktop.ui.ShownSubtitle(subs[0].url, com.lagradost.cloudstream4.desktop.player.SubtitleCues(listOf(com.lagradost.cloudstream4.desktop.player.SubtitleCue(0, 9_000, "I told you <i>never</i> to come back here.\n- And yet, here I am."))))
        val subUi = ui.copy(subtitles = subs.toPersistentList(), loadedSubtitles = kotlinx.collections.immutable.persistentMapOf<String, com.lagradost.cloudstream4.desktop.ui.SubtitleLoad>().putAll(subs.associate { it.url to ready }), shown = shown, subtitleDelayMs = 750)
        val subScene = ImageComposeScene(1400, 1300, Density(1.5f)) {
            CloudStreamTheme(mode = CloudStreamThemeMode.Dark) {
                Box(Modifier.fillMaxSize().background(Color(0xFFD8C9A8))) {
                    com.lagradost.cloudstream4.desktop.ui.SubtitleOverlay(shown.cues.at(1_000), com.lagradost.cloudstream4.desktop.data.SettingsStore.state.value)
                    PlayerPanel(PanelTab.Subtitles, {}, subUi, PlaybackState(), PlayerModel(model.request, PlayerModelTest.FakeEngine()), {})
                }
            }
        }
        repeat(12) { subScene.render(it * 100_000_000L); Thread.sleep(20) }
        File(dir, "subtitles-panel.png").writeBytes(subScene.render(1_500_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        subScene.close()

        val saved = links.take(5).map { SavedLink(it.source, it.name, it.url, it.referer, it.quality, it.headers, it.type) }
        val picker = DownloadPickerState(PlayableEpisode("d", null, null, null), saved.toPersistentList(), loading = true)
        val dialogScene = ImageComposeScene(1400, 900, Density(1.5f)) {
            CloudStreamTheme(mode = CloudStreamThemeMode.Dark) {
                Box(Modifier.fillMaxSize().background(Color(0xFF111111))) {
                    DownloadPickerDialog(picker, "Street Fighter", {}, {})
                }
            }
        }
        // Render after the dialog's fade-in has finished
        repeat(3) { dialogScene.render(it * 500_000_000L) }
        File(dir, "download-picker.png").writeBytes(dialogScene.render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        dialogScene.close()

        val seasonScene = ImageComposeScene(1400, 900, Density(1.5f)) {
            CloudStreamTheme(mode = CloudStreamThemeMode.Dark) {
                Box(Modifier.fillMaxSize().background(Color(0xFF111111))) {
                    SeasonDownloadDialog("The Show · Season 1", 10, 3, {}, {})
                }
            }
        }
        repeat(3) { seasonScene.render(it * 500_000_000L) }
        File(dir, "season-dialog.png").writeBytes(seasonScene.render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        seasonScene.close()
    }
}
