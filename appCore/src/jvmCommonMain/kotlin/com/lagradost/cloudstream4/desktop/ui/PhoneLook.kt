package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream4.desktop.Platform
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * The app on Android phones, in the manner of Windows Phone: huge thin names on the plain
 * background, tabs you swipe between, square pictures and controls, and the accent color for what
 * is chosen. Everything else (tablets, TVs, computers) keeps the usual look: the shared screens ask
 * [phoneLook] where the two differ.
 */

/** Inside the phone's look. Use [phoneLook]. */
internal val LocalPhoneLook = staticCompositionLocalOf { false }

internal val phoneLook: Boolean
    @Composable @ReadOnlyComposable get() = LocalPhoneLook.current

/** Whether this device gets the phone's look: a phone, held either way. */
internal val usePhoneLook: Boolean
    @Composable @ReadOnlyComposable get() = Platform.isPhone && shortSide < 600.dp

/** The phone's width when it's held upright. */
private val shortSide: Dp
    @Composable @ReadOnlyComposable get() {
        val window = LocalWindowInfo.current.containerSize
        return with(LocalDensity.current) { minOf(window.width, window.height).toDp() }
    }

/** On its side, with the bar along the edge rather than below. */
internal val phoneSideways: Boolean
    @Composable @ReadOnlyComposable get() = LocalWindowInfo.current.containerSize.let { it.width > it.height }

internal val PhoneMargin = 20.dp

/** Grey, as the line below each name. */
internal val phoneDim: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** The bar's, menus' and dialogs' own background: a step from the page's. */
internal val phoneChrome: Color
    @Composable @ReadOnlyComposable get() = lerp(MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.onBackground, 0.09f)

/** The accent color for letters and icons on the page, lightened or darkened until it reads there. */
internal val phoneAccent: Color
    @Composable get() {
        val accent = MaterialTheme.colorScheme.primary
        val page = phoneChrome
        return remember(accent, page) { readable(accent, page) }
    }

internal fun readable(color: Color, on: Color): Color {
    val towards = if (on.luminance() < 0.5f) Color.White else Color.Black
    fun contrast(c: Color) = (maxOf(c.luminance(), on.luminance()) + 0.05f) / (minOf(c.luminance(), on.luminance()) + 0.05f)
    return (0..10).map { lerp(color, towards, it / 10f) }.first { contrast(it) >= 4.5f || it == towards }
}

/** Gives [content] the look on phones, and leaves it alone elsewhere. */
@Composable
internal fun PhoneLook(content: @Composable () -> Unit) {
    if (phoneLook || !usePhoneLook) return content()
    val colors = MaterialTheme.colorScheme
    val usual = MaterialTheme.typography
    MaterialTheme(
        colorScheme = colors.copy(secondaryContainer = colors.primary, onSecondaryContainer = colors.onPrimary, outlineVariant = colors.onSurfaceVariant),
        shapes = remember { RoundedCornerShape(0.dp).let { Shapes(it, it, it, it, it) } },
        typography = remember(usual) { thin(usual) },
    ) {
        CompositionLocalProvider(LocalPhoneLook provides true, content = content)
    }
}

/** Names large and thin, and what's read in ordinary weight. */
private fun thin(usual: Typography): Typography {
    fun TextStyle.at(size: Int, line: Int, weight: FontWeight = FontWeight.Light) = copy(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = 0.sp)
    return usual.copy(
        displayMedium = usual.displayMedium.at(48, 54), displaySmall = usual.displaySmall.at(42, 48),
        headlineLarge = usual.headlineLarge.at(38, 43), headlineMedium = usual.headlineMedium.at(33, 38), headlineSmall = usual.headlineSmall.at(27, 32),
        titleLarge = usual.titleLarge.at(28, 33), titleMedium = usual.titleMedium.at(21, 26), titleSmall = usual.titleSmall.at(17, 22, FontWeight.Normal),
        labelLarge = usual.labelLarge.at(16, 21, FontWeight.Normal),
    )
}

/** "History & data" as this look writes it: history+data. */
internal fun phoneName(title: String) = title.split(' ').joinToString(" ") { word ->
    // Not PIN, TV, IMDb or S1:E2, which are written that way
    if (word.drop(1).any(Char::isUpperCase)) word else word.lowercase(java.util.Locale.ROOT)
}.replace(" & ", "+")

/** The app's own words for buttons, menus and headings, in small letters on phones. Not for titles or people's names. */
@Composable @ReadOnlyComposable
internal fun named(text: String): String = if (phoneLook) phoneName(text) else text

/** Rounded by [radius], square on phones. */
@Composable @ReadOnlyComposable
internal fun corners(radius: Dp): Shape = if (phoneLook) RectangleShape else RoundedCornerShape(radius)

/** A circle or capsule, square on phones. */
internal val roundShape: Shape
    @Composable @ReadOnlyComposable get() = if (phoneLook) RectangleShape else CircleShape

// ---------- Names ----------

/** As big as the phone is wide allows: the second tab's name always runs off the edge. [size] 1 is a page's, less for tabs inside one. */
@Composable
private fun tabStyle(size: Float = 1f): TextStyle {
    val points = (shortSide.value * 0.14f).coerceIn(44f, 66f) * size
    return MaterialTheme.typography.displayMedium.copy(fontSize = points.sp, lineHeight = (points * 1.2f).sp, fontWeight = FontWeight.Light, letterSpacing = (-0.5).sp)
}

/** The small line at the very top. With [onBack] it leads back, and [backTo] says where to for screen readers. */
@Composable
internal fun SmallTitle(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, backTo: String = "Back", onBack: (() -> Unit)? = null) {
    Row(
        modifier.padding(start = PhoneMargin - 8.dp, top = 6.dp)
            .then(if (onBack != null) Modifier.clickable(onClickLabel = backTo, role = Role.Button, onClick = onBack) else Modifier)
            .height(if (onBack != null) 48.dp else 36.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(20.dp), tint = if (color == Color.Unspecified) MaterialTheme.colorScheme.onBackground else color)
            Spacer(Modifier.width(10.dp))
        }
        Text(text.uppercase(java.util.Locale.ROOT), color = color, style = MaterialTheme.typography.labelLarge, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A page's huge name. One line whatever its length and the phone's text size. */
@Composable
internal fun PhoneTitle(text: String, modifier: Modifier = Modifier) {
    val style = tabStyle()
    BasicText(
        text,
        modifier.fillMaxWidth().padding(start = PhoneMargin, end = PhoneMargin, bottom = 10.dp).semantics { heading() },
        style = style.copy(color = MaterialTheme.colorScheme.onBackground),
        maxLines = 1, softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = style.fontSize),
    )
}

/** The pager under [TabNames]. With more than one tab they go round: after the last comes the first. */
@Composable
internal fun rememberTabs(count: Int, first: Int = 0): PagerState =
    rememberPagerState(initialPage = if (count > 1) count * 500 + first else 0) { if (count > 1) count * 1_000 else 1 }

/** The page of [tab] nearest to the one showing. */
internal fun PagerState.nearest(tab: Int, count: Int): Int {
    if (count < 2) return 0
    val ahead = (tab - currentPage).mod(count)
    return if (ahead <= count / 2) currentPage + ahead else currentPage + ahead - count
}

/** The big tab names. They follow the finger, and the next one shows at the edge. */
@Composable
internal fun TabNames(names: List<String>, pager: PagerState, modifier: Modifier = Modifier, size: Float = 1f) {
    val scope = rememberCoroutineScope()
    fun position() = pager.currentPage + pager.currentPageOffsetFraction
    // The leftmost name: changes once per tab, not with every step of a swipe
    val first by remember(pager) { derivedStateOf { floor(position() + 0.001f).toInt() } }
    val style = tabStyle(size)
    Layout(
        modifier = modifier.fillMaxWidth().clipToBounds(),
        content = {
            // One tab has nothing to go round to
            for (i in first..(if (names.size > 1) first + names.size else first)) key(i) {
                Text(
                    names[i.mod(names.size)],
                    Modifier
                        .graphicsLayer {
                            alpha = 1f - 0.65f * abs(i - position()).coerceIn(0f, 1f)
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
            var x = PhoneMargin.roundToPx() - ((position() - first).coerceIn(0f, 1f) * (placed.first().width + gap)).roundToInt()
            placed.forEach { it.place(x, 0); x += it.width + gap }
        }
    }
}

/** A big name with a grey line below, leaning in where it's touched. */
@Composable
internal fun BigRow(title: String, summary: String?, attention: Boolean = false, inset: Boolean = true, color: Color = Color.Unspecified, onClick: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    Column(
        Modifier.fillMaxWidth().lean(touches)
            .clickable(touches, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (inset) PhoneMargin else 0.dp, vertical = 9.dp),
    ) {
        Text(title, color = color, fontSize = 29.sp, lineHeight = 34.sp, fontWeight = FontWeight.Light, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (summary != null) Text(
            summary, fontSize = 14.sp, lineHeight = 19.sp,
            color = if (attention) MaterialTheme.colorScheme.secondary else phoneDim,
            fontWeight = if (attention) FontWeight.Bold else null,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A heading between two parts of a page. */
@Composable
internal fun PhoneSection(title: String) =
    Text(phoneName(title), Modifier.padding(top = 26.dp, bottom = 6.dp).semantics { heading() }, fontSize = 29.sp, lineHeight = 34.sp, fontWeight = FontWeight.Light)

/** Undoes the side margins of the page around it. */
internal fun Modifier.bleed(margin: Dp): Modifier = layout { measurable, constraints ->
    val extra = margin.roundToPx()
    val placed = measurable.measure(constraints.copy(minWidth = 0, maxWidth = constraints.maxWidth + extra * 2))
    layout(constraints.maxWidth, placed.height) { placed.place(-extra, 0) }
}

/**
 * A square button: the accent color for a page's [main] one, an outline for the others. Without
 * [text] it's as wide as it's high, and says [description].
 */
@Composable
internal fun PhoneButton(
    text: String?, icon: ImageVector?, modifier: Modifier = Modifier, main: Boolean = false, enabled: Boolean = true,
    description: String? = null, color: Color = LocalContentColor.current, onClick: () -> Unit,
) {
    val touches = remember { MutableInteractionSource() }
    val on = if (main) MaterialTheme.colorScheme.onPrimary else color
    Row(
        modifier.lean(touches)
            .then(if (main) Modifier.background(MaterialTheme.colorScheme.primary) else Modifier.border(2.dp, on.copy(alpha = if (enabled) 1f else 0.3f)))
            .clickable(touches, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minWidth = 46.dp, minHeight = 46.dp).padding(horizontal = if (text == null) 10.dp else 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        val shown = on.copy(alpha = if (enabled) 1f else 0.4f)
        if (icon != null) Icon(icon, if (text == null) description else null, Modifier.size(22.dp), tint = shown)
        if (icon != null && text != null) Spacer(Modifier.width(8.dp))
        if (text != null) Text(phoneName(text), color = shown, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------- Touch ----------

/** Tips the content towards the finger while it's pressed. */
@Composable
internal fun Modifier.lean(touches: MutableInteractionSource): Modifier {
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

/**
 * For a row that scrolls sideways inside tabs: a swipe that moved the row doesn't go on into the
 * next tab when it reaches the end. One that starts there does.
 */
@Composable
internal fun Modifier.keepsSwipes(): Modifier = if (!phoneLook) this else nestedScroll(
    remember {
        object : NestedScrollConnection {
            private var moved = false

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.x != 0f) moved = true
                return if (moved) Offset(available.x, 0f) else Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                if (moved) Velocity(available.x, 0f).also { moved = false } else Velocity.Zero
        }
    },
)
