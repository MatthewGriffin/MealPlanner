package com.example.chatgpt_mealplanner.core.ai.orchestrator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrinkOfferTest {
    @Test
    fun aCocktailBecomesACardWithItsWholeRecipe() {
        val offer = parseDrinkOffer(
            """{"title":"Daiquiri","drinkType":"COCKTAIL","ingredients":["2 oz white rum","0.75 oz lime juice"],"steps":["Shake with ice.","Strain."],"glass":"Coupe"}"""
        )!!
        assertTrue(offer.isCocktail)
        assertEquals(1, offer.servings)
        assertEquals("Ingredients:\n- 2 oz white rum\n- 0.75 oz lime juice\n\nMethod:\n1. Shake with ice.\n2. Strain.\n\nGlass: Coupe", offer.recipeText())
    }

    @Test
    fun aDrinkWithoutStepsIsNotACard() {
        assertNull(parseDrinkOffer("""{"title":"Tea","drinkType":"OTHER","ingredients":["200 ml water"],"steps":[]}"""))
    }
}
