package com.lagradost.cloudstream4.desktop.ui

import com.lagradost.cloudstream3.TvType

/** How a kind of media reads on screen: "TV Series", not the code name "TvSeries". */
val TvType.label: String
    get() = when (this) {
        TvType.TvSeries -> "TV Series"
        TvType.AsianDrama -> "Asian Drama"
        TvType.AnimeMovie -> "Anime Movie"
        TvType.OVA -> "OVA"
        TvType.NSFW -> "NSFW"
        TvType.AudioBook -> "Audiobook"
        TvType.CustomMedia, TvType.Others -> "Other"
        else -> name.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")
    }
