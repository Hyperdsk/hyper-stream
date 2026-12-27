package com.lagradost.cloudstream4.desktop

import androidx.compose.ui.graphics.Color
import com.lagradost.cloudstream4.desktop.ui.parseHex
import com.lagradost.cloudstream4.desktop.ui.toHex
import com.lagradost.cloudstream4.desktop.ui.toHsv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ColorPickerTest {
    @Test
    fun hexAndHsvRoundTrip() {
        for (hex in listOf("#0A47F8", "#FF2E97", "#000000", "#FFFFFF", "#7AA2F7", "#A6E22E")) {
            val c = parseHex(hex)!!
            assertEquals(hex, c.toHex())
            val (h, s, v) = c.toHsv().toList()
            assertEquals(hex, Color.hsv(h, s, v).toHex(), "hsv of $hex")
        }
        assertEquals("#123ABC", parseHex("123abc")!!.toHex())
        assertNull(parseHex("#12345"))
        assertNull(parseHex("#GGGGGG"))
    }
}
