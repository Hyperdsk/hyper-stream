package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* Settings on Android phones, in the look of the rest of the app there: see PhoneLook. */

/** The two tabs of the first page. */
internal enum class PhoneSettingsTab(val title: String, val pages: List<SettingsPage>) {
    General("general", listOf(SettingsPage.Sync, SettingsPage.Profiles, SettingsPage.Appearance, SettingsPage.Alerts, SettingsPage.Network, SettingsPage.Data, SettingsPage.Updates)),
    Playback("playback", listOf(SettingsPage.Player, SettingsPage.Subtitles, SettingsPage.Sources, SettingsPage.Extensions, SettingsPage.Downloads, SettingsPage.Trackers)),
}

/** Settings' first page on a phone. The tabs go round: after the last comes the first. */
@Composable
internal fun PhoneSettingsScreen(categories: List<SettingsCategory>, onOpen: (SettingsPage) -> Unit) = PhoneLook {
    val tabs = PhoneSettingsTab.entries
    val pager = rememberTabs(tabs.size)
    Column(Modifier.fillMaxSize()) {
        SmallTitle("Settings")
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
internal fun PhoneSettingsDetail(page: SettingsPage, onBack: () -> Unit, content: @Composable () -> Unit) = PhoneLook {
    Column(Modifier.fillMaxSize()) {
        SmallTitle("Settings", backTo = "Back to Settings", onBack = onBack)
        PhoneTitle(phoneName(page.title))
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = PhoneMargin, end = PhoneMargin, bottom = 24.dp)) { content() }
    }
}

// ---------- Controls shared with the usual settings ----------

/** A switch: square on phones. */
@Composable
internal fun SettingsSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?) {
    if (!phoneLook) return Switch(checked = checked, onCheckedChange = onCheckedChange)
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

/** An option that's on or off, on phones: what it is, "On" or "Off" below, and the switch. */
@Composable
internal fun PhoneToggle(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(text, fontSize = 18.sp, lineHeight = 23.sp)
            Text(if (checked) "On" else "Off", Modifier.clearAndSetSemantics {}, fontSize = 14.sp, color = phoneDim)
        }
        SettingsSwitch(checked, onCheckedChange = null)
    }
}
