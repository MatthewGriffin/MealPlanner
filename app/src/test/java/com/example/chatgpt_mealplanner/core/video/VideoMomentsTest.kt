package com.example.chatgpt_mealplanner.core.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoMomentsTest {
    private fun frames(lengthMs: Long, text: (Long) -> Int = { 0 }) = (0 until lengthMs step 500).map { it to text(it) }

    @Test fun aVideoWithNoWritingIsStillCoveredFromStartToEnd() =
        assertEquals(listOf(1000L, 3000L, 5000L, 7000L, 9000L), VideoMoments.toShow(frames(10_000), 10_000, most = 5))

    @Test fun theFrameWithTheMostWritingStandsForItsSlice() {
        val shown = VideoMoments.toShow(frames(10_000) { if (it == 500L) 40 else 5 }, 10_000, most = 5)
        assertEquals(listOf(500L, 3000L, 5000L, 7000L, 9000L), shown)
    }

    @Test fun neverMoreThanTheWorkerAccepts() {
        val shown = VideoMoments.toShow(frames(300_000), 300_000)
        assertEquals(VideoMoments.MOST, shown.size)
        assertTrue(shown.size <= 12 && shown == shown.sorted())
    }

    @Test fun aVeryShortVideoGivesEachFrameOnce() = assertEquals(listOf(0L, 500L), VideoMoments.toShow(frames(1000), 1000))
}
