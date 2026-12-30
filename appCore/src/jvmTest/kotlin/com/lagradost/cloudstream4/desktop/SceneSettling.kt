package com.lagradost.cloudstream4.desktop

import androidx.compose.ui.ImageComposeScene
import kotlinx.coroutines.delay

/**
 * Compose 1.12.0 now and then loses track of an element in a scene like these ("LayoutNode 739 not
 * found in RectList", all of it in androidx.compose.ui), whatever the test does. Only then is [test]
 * run again, up to twice; any other failure is one.
 */
internal fun retryingComposeCrash(test: () -> Unit) {
    repeat(2) {
        try {
            return test()
        } catch (e: IllegalArgumentException) {
            if ("not found in RectList" !in e.message.orEmpty()) throw e
            System.err.println("Compose lost an element, once more: ${e.message}")
        }
    }
    test()
}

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
        // Freed at once: thousands of them filled the memory before Java saw a reason to clean up
        render(System.nanoTime()).close()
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
