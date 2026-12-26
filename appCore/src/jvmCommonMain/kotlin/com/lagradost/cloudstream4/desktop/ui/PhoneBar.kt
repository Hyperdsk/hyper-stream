package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream4.desktop.data.Profiles

/** Something to do on the page being shown, behind the bar's three dots. */
internal class BarAction(val text: String, val enabled: Boolean = true, val onClick: () -> Unit)

/** One of the bar's icons. [count] shows on it, unless it's 0. */
internal class BarTab(val name: String, val icon: ImageVector, val count: Int, val selected: Boolean, val onClick: () -> Unit)

internal class PhoneBarState {
    var open by mutableStateOf(false)
    var actions by mutableStateOf<List<BarAction>>(emptyList())
        private set
    private var owner: Any? = null

    fun show(page: Any, actions: List<BarAction>) { owner = page; this.actions = actions }

    /** Unless another page has put its own there since. */
    fun clear(page: Any) { if (owner === page) { owner = null; actions = emptyList() } }
}

internal val LocalPhoneBar = staticCompositionLocalOf<PhoneBarState?> { null }

/** What the page that calls this adds to the bar's menu, while it's shown. */
@Composable
internal fun BarMenu(actions: List<BarAction>) {
    val bar = LocalPhoneBar.current ?: return
    val page = remember { Any() }
    SideEffect { bar.show(page, actions) }
    DisposableEffect(bar) { onDispose { bar.clear(page) } }
}

private val Thickness = 52.dp

/**
 * The phone's screen: the page, and the flat bar of icons below it, or beside it when the phone is
 * on its side. The three dots open the bar over the page, with the icons' names and [BarMenu]'s actions.
 */
@Composable
internal fun PhoneFrame(tabs: List<BarTab>, page: Any, content: @Composable () -> Unit) {
    val bar = remember { PhoneBarState() }
    LaunchedEffect(page) { bar.open = false }
    val system = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val sideways = phoneSideways
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalPhoneBar provides bar) {
            Box(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .windowInsetsPadding(system.only(WindowInsetsSides.Bottom))
                    .padding(bottom = if (sideways) 0.dp else Thickness, end = if (sideways) Thickness else 0.dp),
            ) { content() }
        }
        if (bar.open) Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClickLabel = "Close the menu") { bar.open = false })
        if (sideways) Row(Modifier.align(Alignment.CenterEnd).fillMaxHeight().background(phoneChrome).windowInsetsPadding(system.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))) {
            AnimatedVisibility(bar.open, enter = expandHorizontally(), exit = shrinkHorizontally()) { Menu(bar, Modifier.width(260.dp).fillMaxHeight()) }
            Column(Modifier.fillMaxHeight().widthIn(min = Thickness)) {
                Dots(bar, Modifier.weight(1f).width(if (bar.open) 84.dp else Thickness))
                tabs.forEach { TabIcon(it, bar.open, Modifier.weight(1f).width(if (bar.open) 84.dp else Thickness)) }
            }
        } else Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(phoneChrome).windowInsetsPadding(system.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
            Row(Modifier.fillMaxWidth()) {
                tabs.forEach { TabIcon(it, bar.open, Modifier.weight(1f)) }
                Dots(bar, Modifier.width(56.dp).heightIn(min = Thickness))
            }
            AnimatedVisibility(bar.open, enter = expandVertically(), exit = shrinkVertically()) { Menu(bar, Modifier.fillMaxWidth()) }
        }
    }
    PlatformBackHandler(bar.open) { bar.open = false }
}

@Composable
private fun Dots(bar: PhoneBarState, modifier: Modifier) {
    Box(
        modifier.clickable(role = Role.Button, onClickLabel = if (bar.open) "Close the menu" else "Show names and more") { bar.open = !bar.open },
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Default.MoreHoriz, "Menu", Modifier.size(26.dp)) }
}

@Composable
private fun TabIcon(tab: BarTab, named: Boolean, modifier: Modifier) {
    val color = if (tab.selected) phoneAccent else MaterialTheme.colorScheme.onBackground
    Column(
        modifier.heightIn(min = Thickness).selectable(tab.selected, role = Role.Tab, onClick = tab.onClick)
            .semantics(mergeDescendants = true) { contentDescription = if (tab.count > 0) "${tab.name}, ${tab.count}" else tab.name },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box {
            Icon(tab.icon, null, Modifier.size(26.dp), tint = color)
            if (tab.count > 0) Text(
                "${tab.count}",
                Modifier.align(Alignment.TopEnd).offset(x = 13.dp, y = (-5).dp).background(MaterialTheme.colorScheme.primary).padding(horizontal = 4.dp).clearAndSetSemantics {},
                color = MaterialTheme.colorScheme.onPrimary, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1,
            )
        }
        AnimatedVisibility(named) {
            // Whole at any text size
            BasicText(
                phoneName(tab.name), Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 2.dp, bottom = 6.dp).clearAndSetSemantics {},
                style = TextStyle(color = color, fontSize = 12.sp, textAlign = TextAlign.Center, fontFamily = SystemFontFamily),
                maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 12.sp, stepSize = 0.5.sp),
            )
        }
    }
}

@Composable
private fun Menu(bar: PhoneBarState, modifier: Modifier) {
    val profiles by Profiles.state.collectAsState()
    val switch = if (profiles.profiles.size > 1) BarAction("switch profile: ${profiles.current.name}") { Profiles.choose() } else null
    Column(modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        (bar.actions + listOfNotNull(switch)).forEach { action ->
            Text(
                action.text,
                Modifier.fillMaxWidth().clickable(action.enabled, role = Role.Button) { bar.open = false; action.onClick() }.padding(horizontal = PhoneMargin, vertical = 12.dp),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (action.enabled) 1f else 0.4f),
                fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
