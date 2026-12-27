package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.desktop.ui.SourceInfo
import com.lagradost.cloudstream4.desktop.ui.SourceSort
import com.lagradost.cloudstream4.desktop.ui.parseSourceInfo
import kotlin.test.Test
import kotlin.test.assertEquals

class SourceSortTest {
    private fun source(name: String): SourceInfo = parseSourceInfo(name, "Site", 1080, ExtractorLinkType.VIDEO)

    private val list = listOf(
        source("A [x] 781.96MB"), source("B [x]"), source("C [x] 17.07 GB"), source("D [x] 2.85GB"), source("E [x]"), source("F [x] 2.85 GB"),
    )

    private fun order(sort: SourceSort) = sort.sort(list) { it }.joinToString("") { it.provider }

    @Test
    fun sortsAcrossUnitsWithUnknownSizesLast() {
        assertEquals("ABCDEF", order(SourceSort.Default))
        assertEquals("CDFABE", order(SourceSort.Largest))
        assertEquals("ADFCBE", order(SourceSort.Smallest))
    }

    @Test
    fun theDefaultOrderIsUsedWhenNoSizeIsKnown() {
        assertEquals(SourceSort.Largest, SourceSort.of("largest", list))
        assertEquals(SourceSort.Default, SourceSort.of("largest", listOf(source("B [x]"), source("E [x]"))))
        assertEquals(SourceSort.Default, SourceSort.of("something newer", list))
    }
}
