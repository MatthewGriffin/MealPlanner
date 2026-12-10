package com.example.chatgpt_mealplanner.core.ai.context

import com.example.chatgpt_mealplanner.core.ai.context.UserMessageIntentClassifier.isNegativeConfirmation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeRefusalTest {
    @Test
    fun plainRefusalsTurnDownARecipeCard() {
        listOf("no", "No.", "no thanks", "No, thank you!", "cancel", "cancel that", "never mind", "stop", "don't save it", "Don\u2019t add the recipe", "no, don't")
            .forEach { assertTrue(it, isNegativeConfirmation(it)) }
    }

    @Test
    fun askingForADifferentRecipeIsNotARefusal() {
        listOf("I don't want cabbage", "no cabbage please", "don't use onions", "do not make it spicy", "No, swap the mash for chips", "stop adding mushrooms")
            .forEach { assertFalse(it, isNegativeConfirmation(it)) }
    }
}
