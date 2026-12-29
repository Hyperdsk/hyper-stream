package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.ui.HeroCarousel
import com.lagradost.cloudstream4.desktop.ui.HeroPicture
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlin.test.Test
import kotlin.test.assertEquals

/** The remote landing on the banner's button just as the slide changes. */
class HeroFocusTest {
    @Test
    fun aSlideThatIsLeavingStaysWhenTheRemoteLandsOnIt() {
        val buttons = List(2) { FocusRequester() }
        var focused: Int? = null
        val scene = ImageComposeScene(1000, 600, Density(1f)) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                HeroCarousel(listOf(0, 1), picture = { HeroPicture(null) }) { i ->
                    Box(Modifier.size(100.dp, 40.dp).focusRequester(buttons[i]).onFocusChanged { if (it.isFocused) focused = i else if (focused == i) focused = null }.focusable())
                }
            }
        }
        var time = 0L
        fun draw(pictures: Int) = repeat(pictures) { scene.render(time); time += 16_000_000L }
        draw(5)
        // On to the next slide, and the remote reaches the old one's button while it fades out
        scene.sendPointerEvent(PointerEventType.Press, Offset(600f, 100f))
        for (x in 580 downTo 400 step 20) scene.sendPointerEvent(PointerEventType.Move, Offset(x.toFloat(), 100f))
        scene.sendPointerEvent(PointerEventType.Release, Offset(400f, 100f))
        draw(4)
        buttons[0].requestFocus()
        draw(100)
        assertEquals(0, focused, "the button it's on is still there")
        scene.close()
    }
}
