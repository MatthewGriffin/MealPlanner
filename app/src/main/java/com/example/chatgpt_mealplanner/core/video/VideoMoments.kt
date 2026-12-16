package com.example.chatgpt_mealplanner.core.video

/**
 * Which moments of a video Claude is shown. Many recipe videos never say or write the ingredients, so the pictures
 * cover the whole video rather than only the parts with writing on them.
 */
object VideoMoments {
    /** Under the Worker's limit of 12 pictures in a request. */
    const val MOST = 10

    /**
     * One moment from each of [most] equal slices of the video, in time order: the frame with the most writing
     * (amounts are often only on screen for a moment), and among equals the one nearest the middle of the slice.
     * [textPerFrame] is (time in ms, characters read) for each frame looked at.
     */
    fun toShow(textPerFrame: List<Pair<Long, Int>>, lengthMs: Long, most: Int = MOST): List<Long> {
        if (lengthMs <= 0) return emptyList()
        return textPerFrame.groupBy { (at, _) -> (at * most / lengthMs).coerceIn(0, most - 1L) }
            .toSortedMap()
            .map { (slice, frames) ->
                val middle = (slice * 2 + 1) * lengthMs / (most * 2)
                frames.sortedBy { kotlin.math.abs(it.first - middle) }.maxBy { it.second }.first
            }
    }
}
