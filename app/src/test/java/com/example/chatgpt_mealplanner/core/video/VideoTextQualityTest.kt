package com.example.chatgpt_mealplanner.core.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VideoTextQualityTest {
    private val good = """
        0:01 Ingredients
        0:02 2 cups flour
        0:03 1 tsp salt
        0:04 200g butter
        0:05 Mix and bake for 20 minutes
    """.trimIndent()

    @Test fun clearRecipeTextNeedsNoFrames() = assertNull(VideoTextQuality.unclearReason(good, 0.95f))

    @Test fun veryLittleTextIsUnclear() = assertNotNull(VideoTextQuality.unclearReason("0:01 Yum\n0:02 so good", 0.95f))

    @Test fun aWordPerCaptionIsUnclear() {
        val text = (1..10).joinToString("\n") { "0:0$it word$it" }
        assertEquals("the captions are a word or two at a time", VideoTextQuality.unclearReason(text, 0.95f))
    }

    @Test fun fewCookingWordsIsUnclear() {
        val text = (1..6).joinToString("\n") { "0:0$it follow me for more videos like this" }
        assertEquals("it has few cooking words", VideoTextQuality.unclearReason(text, 0.95f))
    }

    @Test fun shakyReadingIsUnclear() = assertEquals("the reading was not confident", VideoTextQuality.unclearReason(good, 0.5f))

    @Test fun framesWithTheMostTextAreChosenApartAndInOrder() {
        val frames = listOf(0L to 5, 500L to 90, 1000L to 80, 4000L to 70, 9000L to 60)
        assertEquals(listOf(500L, 4000L, 9000L), VideoTextQuality.momentsToShow(frames, most = 3))
    }
}
