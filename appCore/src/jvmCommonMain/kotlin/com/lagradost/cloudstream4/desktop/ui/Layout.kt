package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Sizes that change with the window: the Mac app and tablets and TVs use [Regular], phones in
 * portrait (under 600dp wide) use [Compact], with a bottom bar instead of the top bar, narrower
 * margins and smaller posters.
 */
@Immutable
data class AppLayout(
    val compact: Boolean,
    /** Left and right margin of screen content. */
    val gutter: Dp,
    val poster: Dp,
    val widePoster: Dp,
    /** Space between cards in a shelf. */
    val shelfSpacing: Dp,
    /** Continue watching and review cards. */
    val card: Dp,
    /** The big page margin of the details and hero areas. */
    val pageMargin: Dp,
) {
    companion object {
        val Regular = AppLayout(compact = false, gutter = 32.dp, poster = 168.dp, widePoster = 300.dp, shelfSpacing = 20.dp, card = 320.dp, pageMargin = 48.dp)
        val Compact = AppLayout(compact = true, gutter = 16.dp, poster = 112.dp, widePoster = 232.dp, shelfSpacing = 12.dp, card = 260.dp, pageMargin = 16.dp)

        /** TVs are only 960 x 540 points, seen from across the room: smaller cards, so about two rows fit. */
        val Tv = AppLayout(compact = false, gutter = 32.dp, poster = 112.dp, widePoster = 208.dp, shelfSpacing = 14.dp, card = 216.dp, pageMargin = 48.dp)

        /** Phones in their own look (see PhoneLook), whichever way they're held. The first of what's being watched fills most of the [width] across. */
        fun forPhone(width: Dp) = Compact.copy(gutter = PhoneMargin, poster = 116.dp, widePoster = 220.dp, shelfSpacing = 8.dp, card = (width - 56.dp).coerceIn(240.dp, 340.dp), pageMargin = PhoneMargin)

        /** Phones in portrait. Landscape phones, tablets and desktop windows keep the regular layout. */
        fun forWidth(width: Dp) = if (width < 600.dp) Compact else if (com.lagradost.cloudstream4.desktop.Platform.isTv) Tv else Regular
    }
}

val LocalAppLayout = staticCompositionLocalOf { AppLayout.Regular }

val appLayout: AppLayout
    @Composable @ReadOnlyComposable get() = LocalAppLayout.current
