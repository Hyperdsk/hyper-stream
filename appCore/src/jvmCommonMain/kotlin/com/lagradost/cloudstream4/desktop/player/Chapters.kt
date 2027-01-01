package com.lagradost.cloudstream4.desktop.player

/**
 * The parts a video is marked with on the seek bar: the file's own chapters, or else the intro,
 * credits and so on that the skip databases know of ([skips]). Empty when there's nothing to tell apart.
 */
internal fun chapterMarks(chapters: List<Chapter>, skips: List<VideoSkipStamp>, lengthMs: Long): List<Chapter> {
    if (lengthMs <= 0) return emptyList()
    val inside = chapters.filter { it.startMs in 0 until lengthMs }
    if (inside.size > 1) return inside
    val stamps = skips.map { it.stamp }.filter { it.startMs in 0 until lengthMs }.sortedBy { it.startMs }
    if (stamps.isEmpty()) return emptyList()
    return buildList {
        // Seconds between two parts aren't one of their own
        if (stamps.first().startMs > SHORT_MS) add(Chapter(0, "Beginning"))
        stamps.forEachIndexed { i, stamp ->
            add(Chapter(stamp.startMs, stamp.type.label))
            val next = stamps.getOrNull(i + 1)?.startMs ?: lengthMs
            if (next - stamp.endMs > SHORT_MS) add(Chapter(stamp.endMs, "After the ${stamp.type.label.lowercase()}"))
        }
    }
}

private const val SHORT_MS = 10_000L
