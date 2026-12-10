package com.example.chatgpt_mealplanner.core.ai.context

import com.example.chatgpt_mealplanner.core.ai.context.UserMessageIntentClassifier.isNegativeConfirmation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeRefusalTest {
    @Test
    fun aYesWithAChangeIsNotAPlainYes() {
        listOf("yes but don't add cabbage", "yes, but no cabbage", "yes without the onions", "yeah don\u2019t use mushrooms", "ok, no cabbage")
            .forEach { assertFalse(it, UserMessageIntentClassifier.isAffirmativeConfirmation(it)) }
        listOf("yes", "yes please", "yes add it", "go ahead")
            .forEach { assertTrue(it, UserMessageIntentClassifier.isAffirmativeConfirmation(it)) }
    }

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
