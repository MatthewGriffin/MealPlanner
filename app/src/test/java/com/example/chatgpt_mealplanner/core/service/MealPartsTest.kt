package com.example.chatgpt_mealplanner.core.service

import com.example.chatgpt_mealplanner.contract.AiProposedAction
import com.example.chatgpt_mealplanner.contract.MealPart
import com.example.chatgpt_mealplanner.contract.MealProposal
import com.example.chatgpt_mealplanner.contract.ProposedIngredient
import com.example.chatgpt_mealplanner.core.database.entity.toEntity
import com.example.chatgpt_mealplanner.core.model.DomainResult
import com.example.chatgpt_mealplanner.core.model.Meal
import com.example.chatgpt_mealplanner.core.model.MealStatus
import com.example.chatgpt_mealplanner.core.util.MealParts
import com.example.chatgpt_mealplanner.feature.chat.MealProposalSaveResolver
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MealPartsTest {
    private val mealDao = FakeMealDao()
    private val inventoryDao = FakeInventoryDao()
    private val transactionDao = FakeTransactionDao()
    private val leftoverDao = FakeLeftoverDao()
    private val service = MealDomainServiceImpl(
        mealDao, inventoryDao, transactionDao, leftoverDao,
        FakeTransactionRunner(mealDao, inventoryDao, transactionDao, leftoverDao)
    )

    private val today = LocalDate.now()
    private val sunday = today.plusDays(5).toString()
    private val saturday = today.plusDays(4).toString()
    private val roast = Meal(id = "roast", date = sunday, title = "Sunday roast")

    private suspend fun planRoast() {
        service.createPlannedMeal(roast, emptyList())
        service.createPlannedMeal(Meal(id = "potatoes", date = sunday, title = "Roast potatoes", parentMealId = "roast"), emptyList())
        service.createPlannedMeal(Meal(id = "puds", date = saturday, title = "Yorkshire puddings", parentMealId = "roast"), emptyList())
    }

    private fun meal(id: String) = mealDao.mealsMap[id]

    @Test
    fun partsAreMadeTheDaysAheadAskedButNeverInThePast() {
        val proposal = MealProposal(
            title = "Sunday roast", ingredients = emptyList(), reasoningSummary = "",
            parts = listOf(MealPart("Gravy", listOf(ProposedIngredient(null, "Stock", 500.0, "MILLILITRE")), daysAhead = 1))
        )
        val (part, ingredients) = MealParts.build(roast, proposal, today).single()
        assertEquals(saturday, part.date)
        assertEquals("roast", part.parentMealId)
        assertEquals(part.id, ingredients.single().mealId)
        assertEquals(today.toString(), MealParts.dateFor(today.plusDays(1).toString(), 3, today))
    }

    @Test
    fun movingTheMealKeepsEachPartTheSameDaysBeforeIt() = runTest {
        planRoast()
        service.moveMeal("roast", today.plusDays(8).toString())
        assertEquals(today.plusDays(8).toString(), meal("potatoes")!!.date)
        assertEquals(today.plusDays(7).toString(), meal("puds")!!.date)

        service.moveMeal("roast", today.toString())
        assertEquals(today.toString(), meal("puds")!!.date)
    }

    @Test
    fun deletingTheMealRemovesUncookedPartsAndKeepsCookedOnes() = runTest {
        planRoast()
        service.markMealCooked("puds")
        assertTrue(service.deletePlannedMeal("roast") is DomainResult.Success)
        assertNull(meal("roast"))
        assertNull(meal("potatoes"))
        assertEquals(MealStatus.COOKED, meal("puds")!!.status)
    }

    @Test
    fun cookingTheMealCooksItsRemainingParts() = runTest {
        planRoast()
        assertTrue(service.markMealCooked("roast") is DomainResult.Success)
        assertEquals(MealStatus.COOKED, meal("potatoes")!!.status)
        assertEquals(MealStatus.COOKED, meal("puds")!!.status)
    }

    @Test
    fun aPartThatCannotBeCookedStopsTheMealAndIsNamed() = runTest {
        planRoast()
        mealDao.insertMealIngredients(
            listOf(com.example.chatgpt_mealplanner.core.model.MealIngredient("i", "potatoes", displayName = "Potatoes", plannedQuantity = 900.0, plannedUnit = com.example.chatgpt_mealplanner.core.model.QuantityUnit.GRAM).toEntity())
        )
        val result = service.markMealCooked("roast")
        assertTrue((result as DomainResult.Failure).error.toString().contains("Roast potatoes"))
        assertEquals(MealStatus.PLANNED, meal("roast")!!.status)
    }

    @Test
    fun skippingAndRestoringTheMealTakesItsPartsWithIt() = runTest {
        planRoast()
        service.markMealSkipped("roast")
        assertEquals(MealStatus.SKIPPED, meal("puds")!!.status)
        service.restoreMealToPlanned("roast")
        assertEquals(MealStatus.PLANNED, meal("puds")!!.status)
    }

    @Test
    fun theDayPickedOnTheCardIsTheOneSaved() {
        val offered = MealProposal(
            title = "Sunday roast", ingredients = emptyList(), reasoningSummary = "",
            parts = listOf(MealPart("Gravy", emptyList()))
        )
        val onScreen = offered.copy(parts = listOf(offered.parts.single().copy(daysAhead = 2)))
        val saved = MealProposalSaveResolver.resolve(onScreen, null, AiProposedAction.SaveMeal(offered))
        assertEquals(2, saved.parts.single().daysAhead)
    }
}
