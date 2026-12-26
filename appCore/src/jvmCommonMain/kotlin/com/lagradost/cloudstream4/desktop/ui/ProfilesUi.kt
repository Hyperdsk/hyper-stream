package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.ui.platform.LocalDensity
import com.lagradost.cloudstream4.desktop.data.ProfilesState
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.data.Profile
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val avatarColors = listOf(0xFF3D6DEB, 0xFFD6455D, 0xFF2E9E6B, 0xFFE08A1E, 0xFF8A56D8, 0xFF1F9AA8).map { Color(it) }

@Composable
internal fun ProfileAvatar(profile: Profile, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(roundShape).background(avatarColors[profile.color.mod(avatarColors.size)]), contentAlignment = Alignment.Center) {
        Text(profile.name.trim().take(1).uppercase().ifEmpty { "?" }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.42f).sp)
    }
}

/** The profile in use, to switch from. Nothing while there's only one. */
@Composable
internal fun ProfileButton(modifier: Modifier = Modifier) {
    val state by Profiles.state.collectAsState()
    if (state.profiles.size < 2) return
    Box(
        modifier.clip(roundShape).clickable(indication = tvIndication ?: LocalIndication.current, interactionSource = null) { Profiles.choose() }
            .padding(4.dp).semantics { contentDescription = "Profile: ${state.current.name}. Switch profile" },
    ) { ProfileAvatar(state.current, 32.dp) }
}

/** "Who's watching?", over the whole app. [onSwitch] is given the chosen profile. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfilePicker(mayClose: Boolean, onClose: () -> Unit, onSwitch: (Profile) -> Unit) {
    val state by Profiles.state.collectAsState()
    var locked by remember { mutableStateOf<Profile?>(null) }
    val first = remember { FocusRequester() }
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.safeDrawing)
            .onPreviewKeyEvent { e ->
                val back = e.key == Key.Escape || e.key == Key.Back
                if (!back || e.type != KeyEventType.KeyUp) return@onPreviewKeyEvent back && (locked != null || mayClose)
                if (locked != null) locked = null else if (mayClose) onClose() else return@onPreviewKeyEvent false
                true
            },
        contentAlignment = Alignment.Center,
    ) {
        val target = locked
        if (target != null) {
            PinPad("Enter the PIN to open ${target.name}", onCancel = { locked = null }) { onSwitch(target) }
            return@Box
        }
        LaunchedEffect(Unit) {
            repeat(10) {
                delay(100)
                if (runCatching { first.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
        }
        if (phoneLook) return@Box ProfileTiles(state, mayClose, onClose) { if (state.needsPin(it)) locked = it else onSwitch(it) }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Who's watching?", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(32.dp))
            FlowRow(Modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                state.profiles.forEach { profile ->
                    val pin = state.needsPin(profile)
                    Column(
                        Modifier.width(if (appLayout.compact) 120.dp else 148.dp).clip(corners(20.dp))
                            .then(if (profile.id == state.current.id) Modifier.focusRequester(first) else Modifier)
                            .clickable(indication = tvIndication ?: LocalIndication.current, interactionSource = null) { if (pin) locked = profile else onSwitch(profile) }
                            .padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        ProfileAvatar(profile, if (appLayout.compact) 84.dp else 108.dp)
                        Spacer(Modifier.height(12.dp))
                        Text(profile.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(Modifier.height(20.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (pin) Icon(Icons.Default.Lock, "Needs the PIN", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (profile.kids) Text("Kids", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (mayClose) {
                Spacer(Modifier.height(20.dp))
                TextButton(onClick = onClose) { Text(named("Cancel")) }
            }
        }
    }
}

/** The profiles on a phone: square tiles in their colors. */
@Composable
private fun ProfileTiles(state: ProfilesState, mayClose: Boolean, onClose: () -> Unit, onPick: (Profile) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        SmallTitle("Hyper Stream", backTo = "Close", onBack = if (mayClose) onClose else null)
        PhoneTitle("who's watching?")
        val columns = if (phoneSideways) 4 else 2
        val large = LocalDensity.current.fontScale > 1.3f
        FlowRow(Modifier.padding(horizontal = PhoneMargin), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), maxItemsInEachRow = columns) {
            state.profiles.forEach { profile ->
                val touches = remember { MutableInteractionSource() }
                Box(
                    Modifier.weight(1f).aspectRatio(1f).lean(touches).background(avatarColors[profile.color.mod(avatarColors.size)])
                        .clickable(touches, null, role = Role.Button) { onPick(profile) }.padding(12.dp),
                ) {
                    Text(profile.name.trim().take(1).uppercase().ifEmpty { "?" }, Modifier.align(if (large) Alignment.TopStart else Alignment.Center).clearAndSetSemantics {}, color = Color.White, fontSize = if (large) 26.sp else 60.sp, fontWeight = FontWeight.Thin)
                    if (state.needsPin(profile)) Icon(Icons.Default.Lock, "Needs the PIN", Modifier.align(Alignment.TopEnd).size(20.dp), tint = Color.White)
                    Column(Modifier.align(Alignment.BottomStart)) {
                        Text(profile.name, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val note = listOfNotNull(if (profile.id == state.current.id) "in use" else null, if (profile.kids) "kids" else null).joinToString(" · ")
                        if (note.isNotEmpty()) Text(note, color = Color.White, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            // Those in the last row are no wider than the others
            repeat((columns - state.profiles.size % columns) % columns) { Spacer(Modifier.weight(1f)) }
        }
        if (mayClose) OutlinedButton(onClose, Modifier.padding(horizontal = PhoneMargin, vertical = 20.dp)) { Text(named("cancel")) }
    }
}

/** Four digits, by buttons a remote can reach or the keyboard. [onRight] once they're the PIN. */
@Composable
internal fun PinPad(title: String, onCancel: () -> Unit, onRight: () -> Unit) {
    val scope = rememberCoroutineScope()
    val state by Profiles.state.collectAsState()
    var note by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { Profiles.removeForgottenPin() }
    DigitPad(title, note, busy = checking, onCancel = onCancel, below = {
        val reset = state.pinResetAt
        if (reset != null) {
            val hours = ((reset - System.currentTimeMillis()) / 3_600_000).coerceAtLeast(0) + 1
            Text(
                "The PIN was reported forgotten and will be removed in about $hours ${if (hours == 1L) "hour" else "hours"}. Entering it stops that.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 320.dp),
            )
        } else {
            TextButton(onClick = { Profiles.forgotPin() }) { Text(named("Forgot the PIN?")) }
        }
    }) { pin ->
        checking = true
        scope.launch {
            val right = withContext(Dispatchers.Default) { Profiles.checkPin(pin) }
            checking = false
            if (right) onRight()
            else note = Profiles.pinWait().let { if (it > 0) "Too many tries. Wait $it seconds." else "That's not the PIN." }
        }
    }
}

@Composable
private fun DigitPad(title: String, note: String?, busy: Boolean, onCancel: () -> Unit, below: @Composable () -> Unit = {}, onDigits: (String) -> Unit) {
    var digits by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    fun add(d: Char) {
        if (busy || digits.length >= 4) return
        digits += d
        if (digits.length == 4) { onDigits(digits); digits = "" }
    }
    LaunchedEffect(Unit) {
        repeat(10) {
            delay(80)
            if (runCatching { focus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    Column(
        Modifier.onPreviewKeyEvent { e ->
            val digit = DIGIT_KEYS[e.key]
            if (digit == null && e.key != Key.Backspace) return@onPreviewKeyEvent false
            if (e.type == KeyEventType.KeyDown) if (digit != null) add(digit) else digits = digits.dropLast(1)
            true
        }.verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = if (phoneLook) FontWeight.Light else FontWeight.SemiBold, textAlign = TextAlign.Center)
        Row(Modifier.padding(vertical = 8.dp).semantics { contentDescription = "${digits.length} of 4 digits" }, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(4) { i -> Box(Modifier.size(14.dp).clip(roundShape).background(MaterialTheme.colorScheme.onBackground.copy(alpha = if (i < digits.length) 1f else 0.2f))) }
        }
        Text(note ?: " ", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        val size = if (Platform.isTv) 52.dp else 64.dp
        listOf("123", "456", "789").forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { d -> PadKey(size, "$d", if (d == '1') Modifier.focusRequester(focus) else Modifier, onClick = { add(d) }) { Text("$d", style = MaterialTheme.typography.titleLarge) } }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Spacer(Modifier.size(size))
            PadKey(size, "0", onClick = { add('0') }) { Text("0", style = MaterialTheme.typography.titleLarge) }
            PadKey(size, "Delete", onClick = { digits = digits.dropLast(1) }) { Icon(Icons.AutoMirrored.Filled.Backspace, null, Modifier.size(22.dp)) }
        }
        below()
        TextButton(onClick = onCancel) { Text(named("Cancel")) }
    }
}

private val DIGIT_KEYS: Map<Key, Char> = mapOf(
    Key.Zero to '0', Key.One to '1', Key.Two to '2', Key.Three to '3', Key.Four to '4', Key.Five to '5', Key.Six to '6', Key.Seven to '7', Key.Eight to '8', Key.Nine to '9',
    Key.NumPad0 to '0', Key.NumPad1 to '1', Key.NumPad2 to '2', Key.NumPad3 to '3', Key.NumPad4 to '4', Key.NumPad5 to '5', Key.NumPad6 to '6', Key.NumPad7 to '7', Key.NumPad8 to '8', Key.NumPad9 to '9',
)

@Composable
private fun PadKey(size: Dp, name: String, modifier: Modifier = Modifier, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier.size(size).clip(roundShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(indication = tvIndication ?: LocalIndication.current, interactionSource = null, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** In place of Settings and Extensions in a kids profile. */
@Composable
internal fun LockedScreen() {
    val state by Profiles.state.collectAsState()
    MessageBox(
        "Not in ${state.current.name}'s profile", "Switch to another profile to change settings and extensions.", "Switch profile",
    ) { Profiles.choose() }
}

/** Settings > Profiles. */
@Composable
internal fun ProfileSettings() {
    val nav = LocalNavigator.current
    val state by Profiles.state.collectAsState()
    var askPin by remember { mutableStateOf<PinStep?>(null) }
    LaunchedEffect(Unit) { Profiles.removeForgottenPin() }

    Text(
        "Each profile has its own library, watch progress and searches. Settings, extensions and downloads are shared.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    state.profiles.forEach { profile ->
        ProfileRow({ ProfileAvatar(profile, 40.dp) }, profile.name, listOfNotNull(if (profile.id == state.current.id) "In use" else null, if (profile.kids) "Kids · up to age ${profile.maxAge}" else null).joinToString(" · ").ifEmpty { null }) {
            nav.stack.add(Route.EditProfile(profile.id))
        }
    }
    if (state.profiles.size < Profiles.MAX) {
        ProfileRow({ Icon(Icons.Default.Add, null, Modifier.size(40.dp).padding(8.dp)) }, "Add a profile", null) { nav.stack.add(Route.EditProfile(null)) }
    }
    if (state.profiles.size > 1) {
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().clickable { Profiles.setAskAtStart(!state.askAtStart) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ask who's watching when the app opens", Modifier.weight(1f))
            SettingsSwitch(state.askAtStart, { Profiles.setAskAtStart(it) })
        }
    }
    Text("PIN", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 22.dp, bottom = 8.dp))
    Text(
        if (state.hasPin) "Opening a profile that isn't for kids needs the PIN, as long as there is a kids profile."
        else "With a PIN, children can't leave their profile by themselves.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ButtonRow(Modifier.padding(top = 8.dp)) {
        if (state.hasPin) {
            OutlinedButton(onClick = { askPin = PinStep.OldThenNew }) { Text(named("Change PIN")) }
            OutlinedButton(onClick = { askPin = PinStep.OldThenRemove }) { Text(named("Remove PIN")) }
        } else {
            OutlinedButton(onClick = { askPin = PinStep.New }) { Text(named("Set a PIN")) }
        }
    }
    askPin?.let { step -> PinDialog(step, onDone = { askPin = null }) }
}

private enum class PinStep { New, OldThenNew, OldThenRemove }

@Composable
private fun PinDialog(first: PinStep, onDone: () -> Unit) {
    var step by remember { mutableStateOf(first) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val phone = phoneLook
    androidx.compose.ui.window.Dialog(onDismissRequest = onDone) {
        Box(Modifier.clip(corners(24.dp)).background(if (phone) phoneChrome else MaterialTheme.colorScheme.surfaceContainer).padding(12.dp), contentAlignment = Alignment.Center) {
            when (step) {
                PinStep.New -> androidx.compose.runtime.key(chosen == null) {
                    DigitPad(if (chosen == null) "Choose a PIN" else "Enter it again", note, busy = false, onCancel = onDone) { digits ->
                        when (chosen) {
                            null -> { chosen = digits; note = null }
                            digits -> { Profiles.setPin(digits); onDone() }
                            else -> { chosen = null; note = "Those weren't the same. Choose a PIN again." }
                        }
                    }
                }
                PinStep.OldThenNew -> PinPad("Enter the current PIN", onDone) { step = PinStep.New }
                PinStep.OldThenRemove -> PinPad("Enter the current PIN", onDone) { Profiles.setPin(null); onDone() }
            }
        }
    }
}

@Composable
private fun ProfileRow(icon: @Composable () -> Unit, title: String, note: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(corners(12.dp)).clickable(indication = tvIndication ?: LocalIndication.current, interactionSource = null, onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Makes or changes a profile. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditProfileScreen(id: String?) {
    val nav = LocalNavigator.current
    val state by Profiles.state.collectAsState()
    val existing = state.profiles.firstOrNull { it.id == id }
    val newId = rememberSaveable { Profiles.newId() }
    var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
    var color by rememberSaveable { mutableIntStateOf(existing?.color ?: state.profiles.size) }
    var kids by rememberSaveable { mutableStateOf(existing?.kids == true) }
    var maxAge by rememberSaveable { mutableIntStateOf(existing?.maxAge ?: 10) }
    var allowed by rememberSaveable { mutableStateOf(existing?.extensions.orEmpty()) }
    var deleting by remember { mutableStateOf(false) }
    // All of them, whatever profile this is
    val extensions by ExtensionManager.state.collectAsState()
    val names = remember(extensions.providersVersion) { ExtensionManager.providers().map { it.name }.distinct() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = appLayout.gutter, vertical = if (phoneLook) 0.dp else 16.dp).wrapContentWidth(Alignment.Start).widthIn(max = 760.dp)) {
        if (phoneLook) Column(Modifier.bleed(PhoneMargin)) {
            SmallTitle("Profiles", backTo = "Back", onBack = nav::back)
            PhoneTitle(if (existing == null) "new profile" else "edit profile")
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!Platform.isTv) GlassButton(Icons.AutoMirrored.Filled.ArrowBack, "Back") { nav.back() }
            Text(if (existing == null) "New profile" else "Edit profile", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProfileAvatar(Profile("preview", name, color), 64.dp)
            Spacer(Modifier.width(18.dp))
            TvTextFieldBox(Modifier.widthIn(max = 360.dp)) { field -> OutlinedTextField(name, { name = it.take(30) }, field, label = { Text("Name") }, singleLine = true) }
        }
        FlowRow(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            avatarColors.forEachIndexed { i, c ->
                val selected = color.mod(avatarColors.size) == i
                Box(
                    Modifier.size(40.dp).clip(roundShape).background(c).border(if (selected) 3.dp else 0.dp, if (selected) MaterialTheme.colorScheme.onBackground else Color.Transparent, roundShape)
                        .clickable(indication = tvIndication ?: LocalIndication.current, interactionSource = null) { color = i }.semantics { contentDescription = "Color ${i + 1}" },
                    contentAlignment = Alignment.Center,
                ) { if (selected) Icon(Icons.Default.Check, null, tint = Color.White) }
            }
        }
        if (existing?.isMain != true) {
            Row(Modifier.fillMaxWidth().padding(top = 20.dp).clickable { kids = !kids }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("For kids")
                    Text("Only the extensions you choose, and no Settings", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SettingsSwitch(kids) { kids = it }
            }
        }
        if (kids) {
            Text("Highest age rating", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(7, 10, 13, 16).forEach { age -> FilterChip(maxAge == age, { maxAge = age }, { Text("$age") }) }
            }
            Text(
                "Titles rated above this are blocked. Many extensions don't give a rating, and titles without one can be opened, so what matters most is which extensions you allow.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
            )
            Text("Extensions this profile can use", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
            if (names.isEmpty()) Text("No extensions are installed yet.", style = MaterialTheme.typography.bodyMedium)
            names.forEach { extension ->
                val on = extension in allowed
                fun flip() { allowed = if (on) allowed - extension else allowed + extension }
                Row(Modifier.fillMaxWidth().clickable { flip() }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(on, { flip() })
                    Text(extension)
                }
            }
        }
        ButtonRow(Modifier.padding(top = 24.dp)) {
            Button(
                enabled = name.isNotBlank() && (!kids || allowed.isNotEmpty()),
                onClick = {
                    Profiles.save((existing ?: Profile(newId, "")).copy(name = name, color = color, kids = kids, maxAge = maxAge, extensions = if (kids) allowed else emptyList()))
                    nav.back()
                },
            ) { Text(named(if (existing == null) "Add profile" else "Save")) }
            if (existing != null && !existing.isMain) OutlinedButton(onClick = { deleting = true }) { Text(named("Delete profile")) }
        }
        if (kids && allowed.isEmpty()) Text("Choose at least one extension.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        if (kids && !state.hasPin) Text("Set a PIN in Settings > Profiles too, or this profile can be left without one.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    }
    if (deleting && existing != null) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete ${existing.name}?") },
            text = { Text("Its library, watch progress and searches are deleted, on your synced devices too. This can't be undone.") },
            confirmButton = { TextButton(onClick = { deleting = false; Profiles.remove(existing.id); nav.back() }) { Text(named("Delete")) } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(named("Cancel")) } },
        )
    }
}
