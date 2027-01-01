package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.party.Finding
import com.lagradost.cloudstream4.desktop.party.Packet
import com.lagradost.cloudstream4.desktop.party.Phase
import com.lagradost.cloudstream4.desktop.party.Reaction
import com.lagradost.cloudstream4.desktop.party.RoomCode
import com.lagradost.cloudstream4.desktop.party.RoomExtension
import com.lagradost.cloudstream4.desktop.party.RoomLine
import com.lagradost.cloudstream4.desktop.party.RoomLink
import com.lagradost.cloudstream4.desktop.party.RoomMember
import com.lagradost.cloudstream4.desktop.party.RoomName
import com.lagradost.cloudstream4.desktop.party.RoomState
import com.lagradost.cloudstream4.desktop.party.Together
import com.lagradost.cloudstream4.desktop.party.TitleFinder
import com.lagradost.cloudstream4.desktop.party.WatchTogether
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlin.math.abs

/** The app's room; tests put their own here. */
val LocalTogether = staticCompositionLocalOf { WatchTogether.app }

// ---------- Starting and joining ----------

/**
 * Starts a room or joins one. [onStart]: starts one with the video that's open; null where there is
 * none, and then it says how to.
 */
@Composable
internal fun RoomEntry(problem: String?, connecting: Boolean, onStart: ((String) -> Unit)?, onJoin: (code: String, name: String) -> Unit, first: FocusRequester? = null) {
    var name by rememberSaveable { mutableStateOf(RoomName.get()) }
    var code by rememberSaveable { mutableStateOf("") }
    val dim = LocalContentColor.current.copy(alpha = 0.7f)
    val starts = if (first != null) Modifier.focusRequester(first) else Modifier
    val named = remember { name.isNotEmpty() }
    fun join() { if (code.isNotBlank() && !connecting) onJoin(code, name) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Play, pause and skip together. Everyone streams the video on their own device; only what plays and the chat go through the room, encrypted.",
            style = MaterialTheme.typography.bodyMedium, color = dim,
        )
        TvTextFieldBox(Modifier.fillMaxWidth().tvStartHere(onStart == null && !named)) { field ->
            OutlinedTextField(
                name, { name = it.take(Packet.MAX_NAME) }, field, label = { Text("Your name, for the others") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            )
        }
        if (onStart != null) {
            Button({ onStart(name) }, starts.fillMaxWidth(), enabled = !connecting) {
                Icon(Icons.Default.Groups, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Start a room")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                HorizontalDivider(Modifier.weight(1f), color = dim.copy(alpha = 0.25f))
                Text("or join a friend's", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelMedium, color = dim)
                HorizontalDivider(Modifier.weight(1f), color = dim.copy(alpha = 0.25f))
            }
        }
        TvTextFieldBox(Modifier.fillMaxWidth().tvStartHere(onStart == null && named)) { field ->
            OutlinedTextField(
                code, { code = it.take(16).uppercase() }, field, label = { Text("Room code") }, placeholder = { Text("A-K7QM-4XPD") }, singleLine = true,
                isError = problem != null,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { join() }),
            )
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        val label: @Composable () -> Unit = { Text(if (connecting) "Joining…" else "Join the room") }
        if (onStart != null) OutlinedButton(::join, Modifier.fillMaxWidth(), enabled = code.isNotBlank() && !connecting) { label() }
        else Button(::join, Modifier.fillMaxWidth(), enabled = code.isNotBlank() && !connecting) { label() }
        if (onStart == null) Text("To start one, play something and choose Watch together in the player.", style = MaterialTheme.typography.bodySmall, color = dim)
    }
}

/** Outside the player: joins a room, or shows the one this device is in. */
@Composable
fun RoomDialog(state: Together, app: WatchTogether, onClose: () -> Unit) {
    val room = state.room
    val wasIn = remember { state.joined }
    // In: the app opens the video by itself
    LaunchedEffect(state.joined) { if (state.joined && !wasIn) onClose() }
    if (room != null && state.joined) {
        val media = room.playback?.media
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text("Watching together") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (media != null) Text(listOfNotNull(media.title.name, media.episodeLabel()).joinToString(" · "), style = MaterialTheme.typography.titleMedium)
                    CodeRow(state.code.orEmpty())
                    Members(room, app::mute, quiet = true)
                }
            },
            confirmButton = { if (media != null) Button({ app.openVideo(); onClose() }, Modifier.tvStartHere()) { Text("Open the video") } },
            dismissButton = { TextButton({ app.leave(); onClose() }) { Text("Leave the room") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { app.forgetProblem(); onClose() },
        title = { Text("Watch together") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RoomEntry(state.problem, connecting = state.code != null, onStart = null, onJoin = { code, name -> app.join(code, name) })
            }
        },
        confirmButton = {},
        dismissButton = { TextButton({ if (state.code != null) app.leave(); app.forgetProblem(); onClose() }) { Text("Close") } },
    )
}

/** Says that the room's video is being looked for here, or that none of the extensions has it. */
@Composable
fun FindingDialog(finding: Finding, app: WatchTogether) {
    val title = finding.media.title
    finding.offer?.let { return InstallDialog(finding, it, app) }
    val installed = remember(finding) { TitleFinder.has(title.apiName) }
    AlertDialog(
        onDismissRequest = app::forgetFinding,
        title = { Text(if (finding.failed) (if (installed) "Couldn't open ${title.name}" else "${title.name} isn't in your extensions") else "Finding ${title.name}") },
        text = {
            if (finding.failed) {
                Text(
                    (if (installed) "The others watch it from ${title.apiName}. You have that extension too, but it didn't find the video. Try again in a moment." else if (title.apiName.isNotEmpty()) "The others watch it from ${title.apiName}. Install or turn on that extension, then try again." else "Install or turn on an extension that has it, then try again.") +
                        " You stay in the room until you leave it.",
                )
            } else Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                Spacer(Modifier.width(14.dp))
                Text("Looking through your extensions" + (finding.media.episodeLabel()?.let { " for $it" } ?: "") + ".")
            }
        },
        confirmButton = { if (finding.failed) Button(app::openVideo, Modifier.tvStartHere()) { Text("Try again") } },
        dismissButton = { TextButton(app::forgetFinding, Modifier.tvStartHere(!finding.failed)) { Text(if (finding.failed) "Close" else "Cancel") } },
    )
}

/** Whether to install the extension the others use. Its code would run here on a friend's word, so it says where it's from. */
@Composable
private fun InstallDialog(finding: Finding, offer: RoomExtension, app: WatchTogether) = AlertDialog(
    onDismissRequest = { if (!finding.installing) app.forgetFinding() },
    title = { Text("Install ${offer.internalName}?") },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("The others watch ${finding.media.title.name} with this extension, which you don't have. It comes from:")
            Text(offer.repositoryUrl, style = MaterialTheme.typography.bodySmall)
            Text("Extensions run code on this device. Install it only if you trust whoever shared this room.")
            finding.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    },
    confirmButton = {
        // Not turned off while it works: a TV remote on it would have nowhere to be
        Button(app::installOffer) {
            if (finding.installing) {
                CircularProgressIndicator(Modifier.size(18.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(if (finding.installing) "Installing…" else "Install and watch")
        }
    },
    // Where a remote starts: one press must not run someone else's code
    dismissButton = { TextButton(app::forgetFinding, Modifier.tvStartHere(), enabled = !finding.installing) { Text("Not now") } },
)

/** While in a room with no video open: what the others watch, and the way back to it. Remotes have the top bar's button. */
@Composable
fun RoomBar(state: Together, app: WatchTogether, modifier: Modifier = Modifier) {
    val room = state.room ?: return
    if (Platform.isTv || !state.joined || state.watching || state.finding != null) return
    val media = room.playback?.media ?: return
    Surface(modifier.widthIn(max = 560.dp).fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 6.dp) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Groups, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(listOfNotNull(media.title.name, media.episodeLabel()).joinToString(" · "), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val others = room.members.filter { it.id != room.me }.map { it.name }
                Text(
                    if (others.isEmpty()) "Nobody else is in the room" else "In a room with " + others.take(3).joinToString(", ") + if (others.size > 3) " and ${others.size - 3} more" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(app::leave) { Text("Leave") }
            Button(app::openVideo) { Text("Open") }
        }
    }
}

// ---------- The player's side panel ----------

@Composable
private fun CodeRow(code: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Room code", style = MaterialTheme.typography.labelMedium, color = LocalContentColor.current.copy(alpha = 0.7f))
            Text(RoomCode.show(code), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        }
        // A TV has nowhere to paste it
        if (!Platform.isTv) TextButton({ clipboard.setText(AnnotatedString(RoomCode.show(code))); copied = true }) {
            Icon(Icons.Default.ContentCopy, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (copied) "Copied" else "Copy")
        }
    }
}

private fun RoomMember.doing(room: RoomState): String? = when (phase) {
    Phase.Ready -> null
    Phase.Loading -> if (room.playback?.media == null) null else "Loading"
    Phase.Catching -> "Catching up"
    Phase.Held -> "Paused on their device"
    Phase.Away -> "Not watching right now"
}

@Composable
private fun Members(room: RoomState, onMute: (String, Boolean) -> Unit, quiet: Boolean = false) {
    Column {
        room.members.forEach { m ->
            Row(Modifier.fillMaxWidth().height(if (quiet || m.id == room.me) 32.dp else 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(if (m.phase == Phase.Ready) Color(0xFF6FCF7C) else Color(0xFFFFB74D), CircleShape))
                Spacer(Modifier.width(10.dp))
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(m.name, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                val notes = listOfNotNull("you".takeIf { m.id == room.me }, "host".takeIf { m.id == room.playback?.owner }, m.doing(room))
                if (notes.isNotEmpty()) Text(
                    "  " + notes.joinToString(" · "), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = LocalContentColor.current.copy(alpha = 0.65f),
                )
                }
                if (!quiet && m.id != room.me) {
                    IconButton({ onMute(m.id, !m.muted) }, Modifier.size(40.dp)) {
                        Icon(
                            if (m.muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            if (m.muted) "Show what ${m.name} writes" else "Hide what ${m.name} writes",
                            Modifier.size(18.dp), tint = LocalContentColor.current.copy(alpha = if (m.muted) 1f else 0.6f),
                        )
                    }
                }
            }
        }
    }
}

/** What plays next. Films and episodes are added on their own pages. */
@Composable
private fun Queue(room: RoomState, app: WatchTogether) {
    val queue = room.playback?.queue.orEmpty()
    val paused = remember(room) { app.queuePaused() }
    Column {
        Text(if (queue.isEmpty()) "Up next" else "Up next (${queue.size})", fontWeight = FontWeight.Medium)
        if (paused != null) Text(paused, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFFB74D))
        else if (queue.isEmpty()) Text("Open a film or show and choose Queue to line it up.", style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = 0.65f))
        queue.forEachIndexed { i, item ->
            // Focus stays on the one being moved
            key(item.id) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                        Text("${i + 1}. ${item.media.shortName}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text("Added by " + if (item.by == room.me) "you" else room.nameOf(item.by), style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = 0.65f))
                    }
                    if (paused != null) return@Row
                    if (room.mayControl && queue.size > 1) {
                        // At the end it stays enabled on a TV: turned off, the remote's focus would jump away
                        val name = item.media.shortName
                        IconButton({ app.moveQueued(item.id, i - 1) }, Modifier.size(40.dp), enabled = i > 0 || Platform.isTv) { Icon(Icons.Default.KeyboardArrowUp, "Move $name up", Modifier.size(20.dp)) }
                        IconButton({ app.moveQueued(item.id, i + 1) }, Modifier.size(40.dp), enabled = i < queue.lastIndex || Platform.isTv) { Icon(Icons.Default.KeyboardArrowDown, "Move $name down", Modifier.size(20.dp)) }
                    }
                    if (room.mayControl) IconButton({ app.playQueued(item.id) }, Modifier.size(40.dp)) { Icon(Icons.Default.PlayArrow, "Play ${item.media.shortName} now", Modifier.size(20.dp)) }
                    if (room.mayControl || item.by == room.me) IconButton({ app.unqueue(item.id) }, Modifier.size(40.dp)) { Icon(Icons.Default.Close, "Take ${item.media.shortName} off the queue", Modifier.size(18.dp)) }
                }
            }
        }
    }
}

@Composable
private fun ReactionRow(onReact: (String) -> Unit, first: FocusRequester? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Packet.REACTIONS.forEachIndexed { i, emoji ->
            Surface(
                onClick = { onReact(emoji) }, shape = CircleShape, color = Color.White.copy(alpha = 0.08f),
                modifier = (if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier).size(46.dp),
            ) { Box(contentAlignment = Alignment.Center) { Text(emoji, fontSize = 22.sp) } }
        }
    }
}

/** The player's "Together" panel: starting or joining, then who is here, the chat and the reactions. */
@Composable
internal fun ColumnScope.RoomTab(state: Together, app: WatchTogether, model: PlayerModel, current: FocusRequester) = CompositionLocalProvider(LocalContentColor provides Color.White) {
    val room = state.room
    if (room == null || !state.joined) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding().padding(16.dp)) {
            RoomEntry(state.problem, connecting = state.code != null, onStart = { app.start(it, model) }, onJoin = { code, name -> app.join(code, name) }, first = current)
            if (state.code != null) TextButton(app::leave) { Text("Cancel") }
        }
        return@CompositionLocalProvider
    }
    val tv = Platform.isTv
    // The button that started or joined it is gone
    if (tv) LaunchedEffect(Unit) { requestFirst(current) }
    val list = rememberLazyListState()
    LaunchedEffect(room.lines.size) { if (list.firstVisibleItemIndex < 4) list.scrollToItem(0) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, reverseLayout = true, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        items(room.lines.asReversed(), key = { it.id }) { ChatLine(it, mine = it.from == room.me) }
        item(key = "room") {
            Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CodeRow(state.code.orEmpty())
                if (room.link == RoomLink.Lost) Text("The connection dropped. Joining again…", color = Color(0xFFFFB74D), style = MaterialTheme.typography.bodySmall)
                Members(room, app::mute)
                Queue(room, app)
                state.longerMs?.let { VersionShift(it, state.shiftMs, app::shift) }
                if (room.isOwner) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Only I control the video")
                        Text("Otherwise anyone can pause, skip and choose.", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.65f))
                    }
                    Switch(room.playback?.hostOnly == true, app::keepControls)
                }
                OutlinedButton(app::leave) { Text("Leave the room", color = Color.White) }
            }
        }
    }
    Column(Modifier.imePadding().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ReactionRow(app::react, first = current)
        // Writing with a remote takes longer than what there is to say
        if (!tv) {
            var text by rememberSaveable { mutableStateOf("") }
            fun send() { if (app.chat(text)) text = "" }
            OutlinedTextField(
                text, { text = it.take(Packet.MAX_CHAT) }, Modifier.fillMaxWidth(), placeholder = { Text("Message") }, singleLine = true, shape = RoundedCornerShape(24.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                trailingIcon = { IconButton(::send, enabled = text.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Send") } },
            )
        }
    }
}

/** A version of the video that's longer or shorter: the same scene can be earlier or later in it. */
@Composable
private fun VersionShift(longerMs: Long, shiftMs: Long, onShift: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.07f), RoundedCornerShape(12.dp)).padding(12.dp)) {
        Text("Your version is ${WatchClock.length(longerMs)} ${if (longerMs > 0) "longer" else "shorter"}", fontWeight = FontWeight.Medium)
        Text("If you see scenes earlier or later than the others, move yours until they match.", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f))
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            @Composable fun step(label: String, by: Long) = TextButton({ onShift(shiftMs + by) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) { Text(label) }
            step("−5 s", -5_000)
            step("−½ s", -500)
            Text(WatchClock.shift(shiftMs), Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            step("+½ s", 500)
            step("+5 s", 5_000)
        }
    }
}

internal object WatchClock {
    fun length(ms: Long): String = abs(ms / 1000).let { s -> if (s < 60) "$s s" else "${s / 60} min" + if (s % 60 > 0) " ${s % 60} s" else "" }
    fun shift(ms: Long): String = if (ms == 0L) "0 s" else (if (ms > 0) "+" else "−") + abs(ms / 100).let { t -> if (t % 10 == 0L) "${t / 10}" else "${t / 10}.${t % 10}" } + " s"
}

@Composable
private fun ChatLine(line: RoomLine, mine: Boolean) {
    if (line.note) {
        Text("${line.name} ${line.text}", Modifier.fillMaxWidth().padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f))
        return
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(if (mine) "You" else line.name, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = if (mine) Color.White.copy(alpha = 0.7f) else MaterialTheme.colorScheme.primary)
        Text(line.text, style = MaterialTheme.typography.bodyMedium)
    }
}

// ---------- Over the video ----------

/** What's worth knowing without opening the panel: who the video waits for, what was said last, and reactions. */
@Composable
internal fun BoxScope.RoomOverlay(state: Together, reactions: Flow<Reaction>, showLines: Boolean, onCatchUp: () -> Unit) {
    val room = state.room?.takeIf { state.joined && state.watching } ?: return

    val waiting = room.playback?.takeIf { it.playing }?.waiting.orEmpty().filter { it != room.me }
    val banner = when {
        state.held -> "Paused on this device"
        room.link == RoomLink.Lost -> "Reconnecting to the room…"
        waiting.isNotEmpty() -> "Waiting for " + if (waiting.size == 1) room.nameOf(waiting.single()) else "${waiting.size} people"
        else -> null
    }
    // Not for the moment that a jump takes
    var shown by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(banner) {
        if (banner != null && shown == null) delay(600)
        shown = banner
    }
    shown?.let { text ->
        Row(
            Modifier.align(Alignment.TopCenter).padding(top = 72.dp).background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(50))
                .then(if (state.held) Modifier.clickable(onClick = onCatchUp) else Modifier).padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!state.held) {
                CircularProgressIndicator(Modifier.size(14.dp), color = Color.White, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
            }
            Text(text, color = Color.White, style = MaterialTheme.typography.labelLarge)
            if (state.held) Text("  Play to catch up", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }

    // The last few things said, for a few seconds each
    val fresh = remember { mutableStateListOf<RoomLine>() }
    var seen by remember { mutableLongStateOf(room.lines.lastOrNull()?.id ?: 0) }
    LaunchedEffect(room.lines.lastOrNull()?.id) {
        val new = room.lines.filter { it.id > seen && it.from != room.me }
        seen = room.lines.lastOrNull()?.id ?: seen
        fresh += new
        while (fresh.size > 3) fresh.removeAt(0)
    }
    BoxWithConstraints(Modifier.matchParentSize()) {
    // A phone on its side has room for two, and for the reactions under them
    val low = maxHeight < 480.dp
    if (showLines) Column(Modifier.align(Alignment.TopStart).padding(start = 20.dp, top = 76.dp).widthIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        fresh.takeLast(if (low) 2 else 3).forEach { line ->
            key(line.id) {
                var visible by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    visible = true
                    delay(if (line.note) 3_500 else 6_500)
                    visible = false
                    delay(400)
                    fresh -= line
                }
                AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(line.name) }
                            append(if (line.note) " " else "  ")
                            append(line.text)
                        },
                        Modifier.background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                        color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    // Reactions float up on the left, away from the panel and the skip button
    val floating = remember { mutableStateListOf<Reaction>() }
    LaunchedEffect(reactions) { reactions.collect { if (floating.size < 24) floating += it } }
      Box(Modifier.align(Alignment.BottomStart).padding(start = 36.dp, bottom = if (low) 105.dp else 130.dp)) {
        floating.toList().forEach { r ->
            key(r.id) {
                val up = remember { Animatable(0f) }
                LaunchedEffect(Unit) {
                    up.animateTo(1f, tween(2_600, easing = LinearEasing))
                    floating -= r
                }
                Column(
                    Modifier.offset(x = ((r.id * 37) % 90).toInt().dp, y = ((if (low) -45 else -190) * up.value).dp).alpha((3f * (1f - up.value)).coerceAtMost(1f)),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(r.emoji, fontSize = 34.sp)
                    Text(r.name, color = Color.White, style = MaterialTheme.typography.labelSmall, modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
                }
            }
        }
      }
    }
}
