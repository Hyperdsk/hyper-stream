package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream4.desktop.Platform
import kotlinx.coroutines.launch
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * Settings on Android phones, in the manner of Windows Phone: big light names on the plain
 * background, tabs you swipe between, square controls. Everything else keeps the usual look.
 */

/** Inside phone settings, where the shared controls (switches, buttons, labels) turn square. */
internal val LocalPhoneSettings = staticCompositionLocalOf { false }

/** A phone, held either way: tablets have more room on their short side. */
internal val usePhoneSettings: Boolean
    @Composable get() {
        return Platform.isTouch && shortSide < 600.dp
    }

/** The phone's width when it's held upright. */
private val shortSide: Dp
    @Composable get() {
        val window = LocalWindowInfo.current.containerSize
        return with(LocalDensity.current) { minOf(window.width, window.height).toDp() }
    }

private val Margin = 20.dp

/** Grey, as the line below each name. */
private val dim: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** Square corners, and the accent color where something is chosen. */
@Composable
private fun PhoneSettingsTheme(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    MaterialTheme(
        colorScheme = colors.copy(secondaryContainer = colors.primary, onSecondaryContainer = colors.onPrimary, outlineVariant = colors.onSurfaceVariant),
        shapes = RoundedCornerShape(0.dp).let { Shapes(it, it, it, it, it) },
        typography = MaterialTheme.typography,
    ) {
        CompositionLocalProvider(LocalPhoneSettings provides true, content = content)
    }
}

/** "History & data" as this look writes it: history+data. */
private fun phoneName(title: String) = title.lowercase(java.util.Locale.ROOT).replace(" & ", "+")

/** The two tabs of the first page. */
internal enum class PhoneSettingsTab(val title: String, val pages: List<SettingsPage>) {
    General("general", listOf(SettingsPage.Sync, SettingsPage.Profiles, SettingsPage.Appearance, SettingsPage.Alerts, SettingsPage.Network, SettingsPage.Data, SettingsPage.Updates)),
    Playback("playback", listOf(SettingsPage.Player, SettingsPage.Subtitles, SettingsPage.Sources, SettingsPage.Extensions, SettingsPage.Downloads, SettingsPage.Trackers)),
}

/** Settings' first page on a phone. The tabs go round: after the last comes the first. */
@Composable
internal fun PhoneSettingsScreen(categories: List<SettingsCategory>, onOpen: (SettingsPage) -> Unit) = PhoneSettingsTheme {
    val tabs = PhoneSettingsTab.entries
    val pager = rememberPagerState(initialPage = tabs.size * 500) { tabs.size * 1_000 }
    Column(Modifier.fillMaxSize()) {
        SmallTitle("SETTINGS")
        TabNames(tabs.map { it.title }, pager)
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.Top) { page ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 24.dp)) {
                tabs[page % tabs.size].pages.forEach { wanted ->
                    categories.find { it.page == wanted }?.let { BigRow(phoneName(it.page.title), it.summary, it.attention) { onOpen(wanted) } }
                }
            }
        }
    }
}

/** One category's options on a phone. */
@Composable
internal fun PhoneSettingsDetail(page: SettingsPage, onBack: () -> Unit, content: @Composable () -> Unit) = PhoneSettingsTheme {
    Column(Modifier.fillMaxSize()) {
        SmallTitle("SETTINGS", onBack)
        // One line whatever the name's length and the phone's text size
        BasicText(
            phoneName(page.title),
            Modifier.fillMaxWidth().padding(start = Margin, end = Margin, bottom = 10.dp).semantics { heading() },
            style = tabStyle().copy(color = MaterialTheme.colorScheme.onBackground),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = tabStyle().fontSize),
        )
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = Margin, end = Margin, bottom = 24.dp)) { content() }
    }
}

/** As big as the phone is wide allows: the second tab's name always runs off the edge. */
@Composable
private fun tabStyle(): TextStyle {
    val size = (shortSide.value * 0.14f).coerceIn(44f, 66f)
    return MaterialTheme.typography.displayMedium.copy(fontSize = size.sp, lineHeight = (size * 1.2f).sp, fontWeight = FontWeight.Light, letterSpacing = (-0.5).sp)
}

/** The small line at the very top. With [onBack] it leads back to the first page. */
@Composable
private fun SmallTitle(text: String, onBack: (() -> Unit)? = null) {
    Row(
        Modifier.padding(start = Margin - 8.dp, top = 6.dp)
            .then(if (onBack != null) Modifier.clickable(onClickLabel = "Back to Settings", role = Role.Button, onClick = onBack) else Modifier)
            .height(if (onBack != null) 48.dp else 36.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp)
    }
}

/** The big tab names. They follow the finger, and the next one shows at the edge. */
@Composable
private fun TabNames(names: List<String>, pager: PagerState) {
    val scope = rememberCoroutineScope()
    fun position() = pager.currentPage + pager.currentPageOffsetFraction
    // The leftmost name: changes once per tab, not with every step of a swipe
    val first by remember { derivedStateOf { floor(position() + 0.001f).toInt() } }
    val style = tabStyle()
    Layout(
        modifier = Modifier.fillMaxWidth().clipToBounds(),
        content = {
            for (i in first..first + names.size) key(i) {
                Text(
                    names[i.mod(names.size)],
                    Modifier
                        .graphicsLayer {
                            alpha = 1f - 0.65f * kotlin.math.abs(i - position()).coerceIn(0f, 1f)
                            // The first tab again, after the last: only as it slides in, not beside itself
                            if (i == first + names.size) alpha *= (position() - first).coerceIn(0f, 1f)
                        }
                        .clickable(MutableInteractionSource(), indication = null) { scope.launch { pager.animateScrollToPage(i) } }
                        // The one past the last is the first again: named once for screen readers
                        .then(if (i == first + names.size) Modifier.clearAndSetSemantics {} else Modifier.semantics { role = Role.Tab; selected = pager.currentPage == i }),
                    style = style, maxLines = 1, softWrap = false,
                )
            }
        },
    ) { all, constraints ->
        val placed = all.map { it.measure(Constraints()) }
        val gap = 18.dp.roundToPx()
        layout(constraints.maxWidth, placed.maxOf { it.height }) {
            var x = Margin.roundToPx() - ((position() - first).coerceIn(0f, 1f) * (placed.first().width + gap)).roundToInt()
            placed.forEach { it.place(x, 0); x += it.width + gap }
        }
    }
}

/** A big name with a grey line below, leaning in where it's touched. */
@Composable
internal fun BigRow(title: String, summary: String, attention: Boolean = false, inset: Boolean = true, onClick: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    Column(
        Modifier.fillMaxWidth().lean(touches)
            .clickable(touches, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (inset) Margin else 0.dp, vertical = 9.dp),
    ) {
        Text(title, fontSize = 29.sp, lineHeight = 34.sp, fontWeight = FontWeight.Light, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            summary, fontSize = 14.sp, lineHeight = 19.sp,
            color = if (attention) MaterialTheme.colorScheme.secondary else dim,
            fontWeight = if (attention) FontWeight.Bold else null,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A heading between two parts of a page. */
@Composable
internal fun PhoneSection(title: String) =
    Text(phoneName(title), Modifier.padding(top = 26.dp, bottom = 6.dp).semantics { heading() }, fontSize = 29.sp, lineHeight = 34.sp, fontWeight = FontWeight.Light)

/** Tips the content towards the finger while it's pressed. */
@Composable
private fun Modifier.lean(touches: MutableInteractionSource): Modifier {
    var at by remember { mutableStateOf<Offset?>(null) }
    var last by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(touches) {
        touches.interactions.collect {
            when (it) {
                is PressInteraction.Press -> { at = it.pressPosition; last = it.pressPosition }
                is PressInteraction.Release, is PressInteraction.Cancel -> at = null
            }
        }
    }
    val pressed by animateFloatAsState(if (at != null) 1f else 0f)
    return graphicsLayer {
        if (size.width <= 0f || size.height <= 0f) return@graphicsLayer
        rotationY = pressed * 7f * ((last.x / size.width - 0.5f) * 2f).coerceIn(-1f, 1f)
        rotationX = pressed * -9f * ((last.y / size.height - 0.5f) * 2f).coerceIn(-1f, 1f)
        scaleX = 1f - 0.02f * pressed
        scaleY = scaleX
    }
}

// ---------- Controls shared with the usual settings ----------

/** The shape of a settings page's buttons. */
internal val settingsButtonShape: Shape
    @Composable get() = if (LocalPhoneSettings.current) RectangleShape else ButtonDefaults.shape

/** A switch: square in phone settings. */
@Composable
internal fun SettingsSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?) {
    if (!LocalPhoneSettings.current) return Switch(checked = checked, onCheckedChange = onCheckedChange)
    val line = MaterialTheme.colorScheme.onBackground
    val fill by animateColorAsState(if (checked) MaterialTheme.colorScheme.primary else Color.Transparent)
    val thumb by animateDpAsState(if (checked) 42.dp else 0.dp)
    Box(
        Modifier
            .then(if (onCheckedChange != null) Modifier.toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange) else Modifier)
            .padding(vertical = 8.dp).size(54.dp, 28.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.size(54.dp, 24.dp).border(2.dp, line).padding(4.dp).background(fill))
        Box(Modifier.offset(x = thumb).size(12.dp, 28.dp).background(line))
    }
}

/** An option that's on or off, in phone settings: what it is, "On" or "Off" below, and the switch. */
@Composable
internal fun PhoneToggle(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(text, fontSize = 18.sp, lineHeight = 23.sp)
            Text(if (checked) "On" else "Off", Modifier.clearAndSetSemantics {}, fontSize = 14.sp, color = dim)
        }
        SettingsSwitch(checked, onCheckedChange = null)
    }
}
