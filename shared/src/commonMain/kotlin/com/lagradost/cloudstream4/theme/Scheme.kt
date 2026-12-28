package com.lagradost.cloudstream4.theme

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * Maps to the XML custom attrs declared in attrs.xml:
 * TODO: Remove this comment when we migrate fully
 *  and attrs.xml will no longer be used at all.
 *
 * | XML ?attr                | Here               |
 * |--------------------------|--------------------|
 * | primaryBlackBackground   | [background]       |
 * | primaryGrayBackground    | [surfaceVariant]   |
 * | iconGrayBackground       | [surface]          |
 * | boxItemBackground        | [surfaceContainer] |
 * | textColor                | [onBackground]     |
 * | grayTextColor            | [onSurfaceVariant] |
 * | iconColor                | [icon]             |
 * | colorPrimary             | [primary]          |
 * | colorOngoing             | [ongoing]          |
 *
 * All fields are [MutableState] so Compose recomposes automatically
 * if the scheme is swapped at runtime (e.g. user changes theme without restart).
 */
@Stable
class CloudStreamColorScheme(
    background: Color,
    surfaceVariant: Color,
    surface: Color,
    surfaceContainer: Color,
    onBackground: Color,
    onSurfaceVariant: Color,
    icon: Color,
    primary: Color,
    ongoing: Color,
    isLight: Boolean,
) {
    /** primaryBlackBackground */
    var background by mutableStateOf(background)

    /** primaryGrayBackground */
    var surfaceVariant by mutableStateOf(surfaceVariant)

    /** iconGrayBackground */
    var surface by mutableStateOf(surface)

    /** boxItemBackground */
    var surfaceContainer by mutableStateOf(surfaceContainer)

    /** textColor */
    var onBackground by mutableStateOf(onBackground)

    /** grayTextColor */
    var onSurfaceVariant by mutableStateOf(onSurfaceVariant)

    /** iconColor */
    var icon by mutableStateOf(icon)

    /** colorPrimary */
    var primary by mutableStateOf(primary)

    /** colorOngoing */
    var ongoing by mutableStateOf(ongoing)
    var isLight by mutableStateOf(isLight)

    fun copy(
        background: Color = this.background,
        surfaceVariant: Color = this.surfaceVariant,
        surface: Color = this.surface,
        surfaceContainer: Color = this.surfaceContainer,
        onBackground: Color = this.onBackground,
        onSurfaceVariant: Color = this.onSurfaceVariant,
        icon: Color = this.icon,
        primary: Color = this.primary,
        ongoing: Color = this.ongoing,
        isLight: Boolean = this.isLight,
    ) = CloudStreamColorScheme(
        background, surfaceVariant, surface, surfaceContainer,
        onBackground, onSurfaceVariant, icon, primary, ongoing, isLight,
    )
}

internal fun darkScheme() = CloudStreamColorScheme(
    background = CloudStreamPalette.DarkBlackBg,
    surfaceVariant = CloudStreamPalette.DarkPrimaryGrayBg,
    surface = CloudStreamPalette.DarkIconGrayBg,
    surfaceContainer = CloudStreamPalette.DarkBoxItemBg,
    onBackground = CloudStreamPalette.DarkText,
    onSurfaceVariant = CloudStreamPalette.DarkGrayText,
    icon = CloudStreamPalette.DarkIcon,
    primary = CloudStreamPalette.Primary,
    ongoing = CloudStreamPalette.Ongoing,
    isLight = false,
)


internal fun amoledScheme() = darkScheme().copy(
    background = CloudStreamPalette.AmoledBlack,
    surface = CloudStreamPalette.AmoledBlack,
    surfaceVariant = CloudStreamPalette.AmoledBlack,
    surfaceContainer = CloudStreamPalette.AmoledBlack,
)

internal fun amoledLightScheme() = amoledScheme().copy(
    surfaceVariant = CloudStreamPalette.AmoledNearBlack,
)

internal fun lightScheme() = CloudStreamColorScheme(
    background = CloudStreamPalette.LightBlackBg,
    surfaceVariant = CloudStreamPalette.LightPrimaryGrayBg,
    surface = CloudStreamPalette.LightIconGrayBg,
    surfaceContainer = CloudStreamPalette.LightBoxItemBg,
    onBackground = CloudStreamPalette.LightText,
    onSurfaceVariant = CloudStreamPalette.LightGrayText,
    icon = CloudStreamPalette.LightIcon,
    primary = CloudStreamPalette.Primary,
    ongoing = CloudStreamPalette.Ongoing,
    isLight = true,
)

internal fun draculaScheme() = CloudStreamColorScheme(
    background = CloudStreamPalette.DraculaBlackBg,
    surfaceVariant = CloudStreamPalette.DraculaPrimaryGrayBg,
    surface = CloudStreamPalette.DraculaIconGrayBg,
    surfaceContainer = CloudStreamPalette.DraculaBoxItemBg,
    onBackground = CloudStreamPalette.DraculaText,
    onSurfaceVariant = CloudStreamPalette.DraculaGrayText,
    icon = CloudStreamPalette.DraculaIcon,
    primary = CloudStreamPalette.Primary,
    ongoing = CloudStreamPalette.Ongoing,
    isLight = false,
)

internal fun lavenderScheme() = CloudStreamColorScheme(
    background = CloudStreamPalette.LavenderBlackBg,
    surfaceVariant = CloudStreamPalette.LavenderPrimaryGrayBg,
    surface = CloudStreamPalette.LavenderIconGrayBg,
    surfaceContainer = CloudStreamPalette.LavenderBoxItemBg,
    onBackground = CloudStreamPalette.LavenderText,
    onSurfaceVariant = CloudStreamPalette.LavenderGrayText,
    icon = CloudStreamPalette.LavenderIcon,
    primary = CloudStreamPalette.Primary,
    ongoing = CloudStreamPalette.Ongoing,
    isLight = true,
)

internal fun silentBlueScheme() = CloudStreamColorScheme(
    background = CloudStreamPalette.SilentBlueBlackBg,
    surfaceVariant = CloudStreamPalette.SilentBluePrimaryGrayBg,
    surface = CloudStreamPalette.SilentBlueIconGrayBg,
    surfaceContainer = CloudStreamPalette.SilentBlueBoxItemBg,
    onBackground = CloudStreamPalette.SilentBlueText,
    onSurfaceVariant = CloudStreamPalette.SilentBlueGrayText,
    icon = CloudStreamPalette.SilentBlueIcon,
    primary = CloudStreamPalette.Primary,
    ongoing = CloudStreamPalette.Ongoing,
    isLight = false,
)
/** A scheme from raw colors: page background, cards, raised controls, list items, text, secondary text, icons. */
private fun scheme(
    background: Long, surfaceVariant: Long, surface: Long, surfaceContainer: Long,
    text: Long, grayText: Long, icon: Long, isLight: Boolean,
) = CloudStreamColorScheme(
    background = Color(background),
    surfaceVariant = Color(surfaceVariant),
    surface = Color(surface),
    surfaceContainer = Color(surfaceContainer),
    onBackground = Color(text),
    onSurfaceVariant = Color(grayText),
    icon = Color(icon),
    primary = CloudStreamPalette.Primary,
    ongoing = CloudStreamPalette.Ongoing,
    isLight = isLight,
)

internal fun nordScheme() = scheme(0xFF2E3440, 0xFF3B4252, 0xFF434C5E, 0xFF3B4252, 0xFFECEFF4, 0xFFA3ADBF, 0xFF88C0D0, false)
internal fun gruvboxScheme() = scheme(0xFF282828, 0xFF32302F, 0xFF3C3836, 0xFF32302F, 0xFFEBDBB2, 0xFFA89984, 0xFFFABD2F, false)
internal fun catppuccinScheme() = scheme(0xFF1E1E2E, 0xFF313244, 0xFF45475A, 0xFF313244, 0xFFCDD6F4, 0xFFA6ADC8, 0xFFCBA6F7, false)
internal fun tokyoNightScheme() = scheme(0xFF1A1B26, 0xFF24283B, 0xFF2F334D, 0xFF24283B, 0xFFC0CAF5, 0xFF8F98C4, 0xFF7AA2F7, false)
internal fun rosePineScheme() = scheme(0xFF191724, 0xFF26233A, 0xFF393552, 0xFF26233A, 0xFFE0DEF4, 0xFF908CAA, 0xFFEBBCBA, false)
internal fun solarizedLightScheme() = scheme(0xFFFDF6E3, 0xFFEEE8D5, 0xFFE4DDC8, 0xFFEEE8D5, 0xFF073642, 0xFF586E75, 0xFF268BD2, true)
internal fun oneDarkScheme() = scheme(0xFF282C34, 0xFF2F343F, 0xFF3E4451, 0xFF2F343F, 0xFFDCDFE4, 0xFF9DA5B4, 0xFF61AFEF, false)
internal fun monokaiScheme() = scheme(0xFF272822, 0xFF31322B, 0xFF3E3D32, 0xFF31322B, 0xFFF8F8F2, 0xFFA59F85, 0xFFA6E22E, false)
internal fun everforestScheme() = scheme(0xFF2D353B, 0xFF343F44, 0xFF3D484D, 0xFF343F44, 0xFFD3C6AA, 0xFF9DA9A0, 0xFFA7C080, false)
internal fun kanagawaScheme() = scheme(0xFF1F1F28, 0xFF2A2A37, 0xFF363646, 0xFF2A2A37, 0xFFDCD7BA, 0xFF9A9A85, 0xFF7E9CD8, false)
internal fun oceanScheme() = scheme(0xFF0F1C2E, 0xFF162840, 0xFF1F3554, 0xFF162840, 0xFFDDE7F5, 0xFF8BA3C2, 0xFF4FC3F7, false)
internal fun sunsetScheme() = scheme(0xFF1E1420, 0xFF2A1C2C, 0xFF3A2638, 0xFF2A1C2C, 0xFFF6E3DC, 0xFFB79A9E, 0xFFFF8A5B, false)
internal fun cyberpunkScheme() = scheme(0xFF0D0221, 0xFF1A0B33, 0xFF2A1450, 0xFF1A0B33, 0xFFF4F0FF, 0xFF9F8CC9, 0xFFFF2E97, false)
internal fun sepiaScheme() = scheme(0xFFF4ECD8, 0xFFEADFC4, 0xFFDDD0B0, 0xFFEADFC4, 0xFF3B2F1E, 0xFF7A6A52, 0xFF8B5E34, true)
internal fun mintScheme() = scheme(0xFFF1FAF5, 0xFFE3F3EA, 0xFFCFE9DA, 0xFFE3F3EA, 0xFF173A2A, 0xFF5C7D6C, 0xFF2E9D6A, true)
internal fun paperScheme() = scheme(0xFFFFFFFF, 0xFFF3F4F6, 0xFFE5E7EB, 0xFFF3F4F6, 0xFF111827, 0xFF6B7280, 0xFF2563EB, true)
