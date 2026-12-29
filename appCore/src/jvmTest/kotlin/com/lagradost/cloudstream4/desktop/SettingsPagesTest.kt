package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.ui.AppLayout
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LocalAppLayout
import com.lagradost.cloudstream4.desktop.ui.LocalNavigator
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.desktop.ui.SettingsDetailScreen
import com.lagradost.cloudstream4.desktop.ui.SettingsPage
import com.lagradost.cloudstream4.desktop.ui.SettingsScreen
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Settings is a list of categories, each with its own page. With CS_RENDER_DIR set, saves pictures of them. */
class SettingsPagesTest {
    private fun scene(nav: Navigator, width: Int, height: Int, scale: Float = 1f, mode: CloudStreamThemeMode = CloudStreamThemeMode.Dark) =
        ImageComposeScene((width * scale).toInt(), (height * scale).toInt(), Density(scale)) {
            HyperStreamTheme(mode, CloudStreamPrimaryColor.NORMAL) {
                CompositionLocalProvider(LocalNavigator provides nav, LocalAppLayout provides AppLayout.forWidth(width.dp)) {
                    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                        Box(Modifier.fillMaxSize().padding(top = 8.dp)) {
                            when (val route = nav.current) {
                                is Route.SettingsDetail -> SettingsDetailScreen(route.page, playerAvailable = true)
                                else -> SettingsScreen(playerAvailable = true)
                            }
                        }
                    }
                }
            }
        }

    private fun ImageComposeScene.save(name: String) {
        repeat(3) { render(it * 300_000_000L) }
        val dir = System.getenv("CS_RENDER_DIR")?.let(::File) ?: return
        dir.mkdirs()
        File(dir, "settings-$name.png").writeBytes(render(1_500_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }

    @Test
    fun everyCategoryHasAPage() {
        // With TMDB's credit, which shows only in a build with its key
        val key = com.lagradost.cloudstream4.desktop.meta.Tmdb.key
        com.lagradost.cloudstream4.desktop.meta.Tmdb.key = "sample"
        for (page in SettingsPage.entries) {
            val nav = Navigator().apply { openSettings(page) }
            val scene = scene(nav, 1200, 760)
            scene.save("desktop-${page.name}")
            scene.close()
        }
        for ((name, mode) in listOf("dark" to CloudStreamThemeMode.Dark, "light" to CloudStreamThemeMode.Light)) {
            scene(Navigator(), 1200, 760, mode = mode).apply { save("desktop-$name"); close() }
        }
        scene(Navigator(), 390, 760, 2f).apply { save("phone"); close() }
        scene(Navigator().apply { openSettings(SettingsPage.Sources) }, 390, 760, 2f).apply { save("phone-Sources"); close() }
        com.lagradost.cloudstream4.desktop.meta.Tmdb.key = key
    }

    @Test
    fun aCategoryOpensAndBackReturnsToTheList() {
        val nav = Navigator().apply { open(Route.Settings) }
        val scene = scene(nav, 1200, 760)
        fun click(at: Offset) {
            scene.render(0)
            for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) scene.sendPointerEvent(type, at)
            scene.render(500_000_000L)
        }
        click(Offset(400f, 135f)) // the first row
        assertEquals<Route>(Route.SettingsDetail(SettingsPage.Sync), nav.current)
        click(Offset(52f, 56f)) // the arrow beside the title
        assertEquals<Route>(Route.Settings, nav.current)
        scene.close()
    }
}
