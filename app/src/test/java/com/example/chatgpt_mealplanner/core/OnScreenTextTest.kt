package com.example.chatgpt_mealplanner.core

import com.example.chatgpt_mealplanner.core.video.OnScreenText
import org.junit.Assert.assertEquals
import org.junit.Test

class OnScreenTextTest {
    @Test
    fun aCaptionHeldAcrossFramesAppearsOnceWithItsBestReading() {
        val text = OnScreenText.merge(
            listOf(
                0L to listOf("200g plain flour", "TikTok"),
                500L to listOf("200g plain fl0ur"),
                1000L to listOf("200g plain flour"),
                65_000L to listOf("2 eggs")
            )
        )
        assertEquals("0:00 200g plain flour\n1:05 2 eggs", text)
    }

    @Test
    fun differentAmountsStaySeparate() {
        val text = OnScreenText.merge(listOf(0L to listOf("2 tbsp butter"), 500L to listOf("3 tbsp butter")))
        assertEquals("0:00 2 tbsp butter\n0:00 3 tbsp butter", text)
    }

    @Test
    fun wordsTypedOnAFewAtATimeBecomeOneLine() {
        val text = OnScreenText.merge(
            listOf(0L to listOf("Add the"), 500L to listOf("Add the honey"), 1000L to listOf("Add the honey and soy"))
        )
        assertEquals("0:00 Add the honey and soy", text)
    }
}
