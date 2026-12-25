package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.ui.AppLayout
import com.lagradost.cloudstream4.desktop.ui.CloudStreamApp
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LocalAppLayout
import com.lagradost.cloudstream4.desktop.ui.LocalNavigator
import com.lagradost.cloudstream4.desktop.ui.ModelStore
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.PhoneSettingsTab
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.desktop.ui.SettingsDetailScreen
import com.lagradost.cloudstream4.desktop.ui.SettingsPage
import com.lagradost.cloudstream4.desktop.ui.SettingsScreen
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Settings on Android phones: two tabs of big names. With CS_RENDER_DIR set, saves pictures. */
class PhoneSettingsTest {
    @BeforeTest
    fun setUp() {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-phone-settings").toString())
        Platform.touchInTests = true
    }

    @AfterTest
    fun tearDown() {
        Platform.touchInTests = false
    }

    private class Phone(val nav: Navigator, width: Int = 390, height: Int = 760, private val scale: Float = 2f, fontScale: Float = 1f, mode: CloudStreamThemeMode = CloudStreamThemeMode.Dark) {
        private var time = 0L
        val scene = ImageComposeScene((width * scale).toInt(), (height * scale).toInt(), Density(scale, fontScale)) {
            HyperStreamTheme(mode, CloudStreamPrimaryColor.NORMAL) {
                CompositionLocalProvider(LocalNavigator provides nav, LocalAppLayout provides AppLayout.forWidth(width.dp)) {
                    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                        // As the app does: a page keeps its place while another is open on top
                        val saved = rememberSaveableStateHolder()
                        saved.SaveableStateProvider(nav.current.toString()) {
                            Box(Modifier.fillMaxSize()) {
                                when (val route = nav.current) {
                                    is Route.SettingsDetail -> SettingsDetailScreen(route.page, vlcAvailable = true)
                                    else -> SettingsScreen(vlcAvailable = true)
                                }
                            }
                        }
                    }
                }
            }
        }

        fun settle() = repeat(60) { time += 16_000_000L; scene.render(time).close() }

        private fun touch(type: PointerEventType, x: Float, y: Float) =
            scene.sendPointerEvent(type, Offset(x * scale, y * scale), timeMillis = time / 1_000_000, type = PointerType.Touch)

        fun tap(x: Float, y: Float) {
            settle()
            touch(PointerEventType.Press, x, y)
            repeat(4) { time += 16_000_000L; scene.render(time).close() }
            touch(PointerEventType.Release, x, y)
            settle()
        }

        fun swipe(from: Float, to: Float, y: Float) {
            settle()
            touch(PointerEventType.Press, from, y)
            for (i in 1..10) { time += 16_000_000L; touch(PointerEventType.Move, from + (to - from) * i / 10, y); scene.render(time).close() }
            touch(PointerEventType.Release, to, y)
            settle()
        }

        fun picture(name: String? = null): ByteArray {
            settle()
            val bytes = scene.render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes
            val dir = System.getenv("CS_RENDER_DIR")?.let(::File)
            if (name != null && dir != null) { dir.mkdirs(); File(dir, "phone-settings-$name.png").writeBytes(bytes) }
            return bytes
        }
    }

    @Test
    fun everyCategoryIsOnOneTab() {
        assertEquals(SettingsPage.entries.toSet(), PhoneSettingsTab.entries.flatMap { it.pages }.toSet())
        assertEquals(SettingsPage.entries.size, PhoneSettingsTab.entries.sumOf { it.pages.size })
    }

    @Test
    fun swipingChangesTheTabAndBackReturnsToIt() {
        val nav = Navigator().apply { open(Route.Settings) }
        val phone = Phone(nav)
        val general = phone.picture("general")
        phone.tap(100f, 135f)
        assertEquals<Route>(Route.SettingsDetail(SettingsPage.Sync), nav.current)
        nav.back()
        assertContentEquals(general, phone.picture(), "back on the first tab")

        phone.swipe(330f, 40f, 400f)
        val playback = phone.picture("playback")
        assertNotEquals(general.toList(), playback.toList())
        phone.tap(100f, 135f)
        assertEquals<Route>(Route.SettingsDetail(SettingsPage.Player), nav.current)
        phone.tap(60f, 28f) // the arrow and SETTINGS, back
        assertEquals<Route>(Route.Settings, nav.current)
        assertContentEquals(playback, phone.picture(), "back on the tab it was opened from")

        // Round: the name after the last tab is the first one again
        phone.tap(280f, 75f)
        assertContentEquals(general, phone.picture(), "round to the first tab")
        phone.swipe(40f, 330f, 400f)
        assertContentEquals(playback, phone.picture(), "and back the other way")
        phone.scene.close()
    }

    @Test
    fun aSwitchChangesItsSetting() {
        SettingsStore.update { it.copy(autoPlayNext = true) }
        val phone = Phone(Navigator().apply { openSettings(SettingsPage.Player) })
        val on = phone.picture("player")
        phone.tap(100f, 145f)
        assertTrue(!SettingsStore.state.value.autoPlayNext, "off from its name")
        assertNotEquals(on.toList(), phone.picture().toList())
        phone.tap(345f, 145f)
        assertTrue(SettingsStore.state.value.autoPlayNext, "and on again from the switch")
        phone.scene.close()
    }

    @Test
    fun everyPageOpens() {
        for (page in SettingsPage.entries) Phone(Navigator().apply { openSettings(page) }).apply { picture("page-${page.name}"); scene.close() }
        // Large text, a light theme, and the phone on its side
        Phone(Navigator().apply { open(Route.Settings) }, fontScale = 1.5f).apply { picture("large-text"); scene.close() }
        Phone(Navigator().apply { openSettings(SettingsPage.Sources) }, width = 340, fontScale = 1.5f).apply { picture("large-text-Sources"); scene.close() }
        Phone(Navigator().apply { open(Route.Settings) }, mode = CloudStreamThemeMode.Light).apply { picture("light"); scene.close() }
        Phone(Navigator().apply { openSettings(SettingsPage.Appearance) }, mode = CloudStreamThemeMode.Light).apply { picture("light-Appearance"); scene.close() }
        Phone(Navigator().apply { open(Route.Settings) }, width = 448, height = 947).apply { picture("wide-phone"); scene.close() }
        Phone(Navigator().apply { open(Route.Settings) }, width = 760, height = 330).apply { picture("sideways"); scene.close() }
    }

    @Test
    fun theWholeAppShowsThem() {
        val nav = Navigator().apply { open(Route.Settings) }
        val store = ModelStore()
        SettingsStore.update { it.copy(checkForUpdates = false) }
        val scene = ImageComposeScene(780, 1690, Density(2f)) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { CloudStreamApp(nav, store, null) }
            }
        }
        try {
            var time = 0L
            fun settle() = repeat(60) { time += 16_000_000L; scene.render(time).close() }
            settle()
            System.getenv("CS_RENDER_DIR")?.let(::File)?.let { it.mkdirs(); File(it, "phone-settings-app.png").writeBytes(scene.render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes) }
            scene.sendPointerEvent(PointerEventType.Press, Offset(200f, 270f), timeMillis = time / 1_000_000, type = PointerType.Touch)
            settle()
            scene.sendPointerEvent(PointerEventType.Release, Offset(200f, 270f), timeMillis = time / 1_000_000, type = PointerType.Touch)
            settle()
            assertEquals<Route>(Route.SettingsDetail(SettingsPage.Sync), nav.current)
        } finally {
            scene.close()
            store.disposeAll()
        }
    }

    @Test
    fun tabletsAndComputersKeepTheList() {
        fun list(touch: Boolean): ByteArray {
            Platform.touchInTests = touch
            return Phone(Navigator().apply { open(Route.Settings) }, width = 1200, height = 800, scale = 1f).run { picture().also { scene.close() } }
        }
        assertContentEquals(list(touch = false), list(touch = true))
    }
}
