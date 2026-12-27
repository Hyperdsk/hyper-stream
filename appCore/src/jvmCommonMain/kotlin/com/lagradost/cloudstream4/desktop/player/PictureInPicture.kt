package com.lagradost.cloudstream4.desktop.player

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The video in a small window over other apps. While [active] the player shows only the picture.
 * On Android the system does it when the user leaves, and the activity sets [active]. On a computer
 * the app's own window becomes the small one, by [host].
 */
object PictureInPicture {
    val active = MutableStateFlow(false)

    interface Host {
        fun enter()
        fun leave()
    }

    /** Where the player has a button for it: on computers. */
    @Volatile var host: Host? = null
}
