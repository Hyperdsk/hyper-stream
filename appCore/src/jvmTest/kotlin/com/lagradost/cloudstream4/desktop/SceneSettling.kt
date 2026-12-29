package com.lagradost.cloudstream4.desktop

import androidx.compose.ui.ImageComposeScene
import kotlinx.coroutines.delay

/**
 * Draws for at least [ms], and on a busy computer until as many pictures were drawn as that normally
 * is: animations and what follows them go by pictures, so a slow one was looked at halfway. Then until
 * [watched] (such as where the focus is) stays the same, with a little longer for it to be there at all.
 */
internal suspend fun ImageComposeScene.settleUntilStill(ms: Long, watched: (() -> Any?)? = null) {
    val start = System.currentTimeMillis()
    val pictures = (ms / 16).coerceIn(1, 40)
    var drawn = 0
    var same = 0
    var last: Any? = null
    while (true) {
        render(System.nanoTime())
        delay(16)
        drawn++
        val elapsed = System.currentTimeMillis() - start
        val still = if (watched == null) true else {
            val now = watched()
            same = if (now == last) same + 1 else 0
            last = now
            same >= 4 && (now != null || elapsed > ms + 2_000)
        }
        if (elapsed >= ms && drawn >= pictures && (still || elapsed > ms + 10_000)) return
    }
}
