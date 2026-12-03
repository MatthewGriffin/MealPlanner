package com.example.chatgpt_mealplanner.core.service

import com.example.chatgpt_mealplanner.core.model.DomainResult
import com.example.chatgpt_mealplanner.core.model.FoodCategory
import com.example.chatgpt_mealplanner.core.model.InventoryItem
import com.example.chatgpt_mealplanner.core.model.Meal
import com.example.chatgpt_mealplanner.core.model.MealStatus
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import com.example.chatgpt_mealplanner.core.util.LeftoverMeals
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class LeftoverPantryTest {
    private val mealDao = FakeMealDao()
    private val inventoryDao = FakeInventoryDao()
    private val transactionDao = FakeTransactionDao()
    private val leftoverDao = FakeLeftoverDao()
    private val added = mutableListOf<InventoryItem>()
    private val calls = mutableListOf<String>()

    private val inventory: InventoryDomainService = Proxy.newProxyInstance(
        InventoryDomainService::class.java.classLoader, arrayOf(InventoryDomainService::class.java)
    ) { _, method, args ->
        calls += method.name
        if (method.name == "addItem") added += args[0] as InventoryItem
        DomainResult.Success(Unit)
    } as InventoryDomainService

    private val service = MealDomainServiceImpl(
        mealDao, inventoryDao, transactionDao, leftoverDao,
        FakeTransactionRunner(mealDao, inventoryDao, transactionDao, leftoverDao),
        inventoryDomainService = inventory
    )

    @Test
    fun cookingABatchAddsTheExtraPortionsToThePantry() = runTest {
        val meal = Meal(id = "m1", date = "2026-11-16", title = "Chicken risotto", servings = 2, batchPortions = 4, immediatePortions = 2, leftoverPortions = 2)
        service.createPlannedMeal(meal, emptyList())

        assertTrue(service.markMealCooked("m1") is DomainResult.Success)

        val item = added.single()
        assertEquals("Leftover Chicken risotto", item.displayName)
        assertEquals(2.0, item.quantity!!, 0.0)
        assertEquals(QuantityUnit.PORTION, item.quantityUnit)
        assertEquals(FoodCategory.READY_MEALS, item.category)
        assertEquals("m1", LeftoverMeals.sourceMealId(item.notes))
        // Chilled cooked food is flagged to be used first, two days after cooking.
        assertEquals(com.example.chatgpt_mealplanner.core.model.ItemStatus.USE_SOON, item.status)
        assertEquals("2026-11-18", item.useByDate)
    }

    @Test
    fun cookingAnOrdinaryMealAddsNothing() = runTest {
        service.createPlannedMeal(Meal(id = "m2", date = "2026-11-16", title = "Toast"), emptyList())
        service.markMealCooked("m2")
        assertTrue(added.isEmpty())
    }

    @Test
    fun cookingAPlannedLeftoversDayDoesNotAddOrDeductIngredients() = runTest {
        val entry = Meal(id = "l1", date = "2026-11-17", title = "Leftovers: Chicken risotto", notes = LeftoverMeals.noteFor("m1"))
        service.createPlannedMeal(entry, emptyList())

        assertTrue(service.markMealCooked("l1") is DomainResult.Success)

        assertEquals(MealStatus.COOKED, mealDao.getMealWithIngredients("l1")!!.meal.status)
        assertTrue(added.isEmpty())
    }

    @Test
    fun leftoverDaysForFindsOnlyUncookedEntriesOfThatBatch() = runTest {
        service.createPlannedMeal(Meal(id = "a", date = "2026-11-17", title = "Leftovers: X", notes = LeftoverMeals.noteFor("m1")), emptyList())
        service.createPlannedMeal(Meal(id = "b", date = "2026-11-18", title = "Leftovers: X", notes = LeftoverMeals.noteFor("m1")), emptyList())
        service.createPlannedMeal(Meal(id = "c", date = "2026-11-19", title = "Leftovers: Y", notes = LeftoverMeals.noteFor("other")), emptyList())
        service.markMealCooked("b")

        assertEquals(listOf("a"), service.leftoverDaysFor("m1").map { it.id })
    }

    @Test
    fun changeMealSlotMovesAPlannedMealToAnotherMeal() = runTest {
        service.createPlannedMeal(Meal(id = "a", date = "2026-11-17", title = "Leftovers: X", notes = LeftoverMeals.noteFor("m1")), emptyList())

        assertTrue(service.changeMealSlot("a", com.example.chatgpt_mealplanner.core.model.MealType.LUNCH) is DomainResult.Success)
        assertEquals(com.example.chatgpt_mealplanner.core.model.MealType.LUNCH, mealDao.getMealWithIngredients("a")!!.meal.mealType)
    }

    @Test
    fun setLeftoverPortionsMovesThePortionsUpOrDown() = runTest {
        leftoverDao.insertLeftover(
            com.example.chatgpt_mealplanner.core.database.entity.LeftoverEntity(
                id = "lf", sourceMealId = "m9", name = "Chilli", initialPortions = 3, portions = 3,
                storageLocation = com.example.chatgpt_mealplanner.core.model.StorageLocation.FREEZER,
                status = com.example.chatgpt_mealplanner.core.model.LeftoverStatus.AVAILABLE,
                createdDate = "2026-11-16", consumeByDate = null, createdAt = 0L, updatedAt = 0L
            )
        )

        assertTrue(service.setLeftoverPortions("lf", 5) is DomainResult.Success)
        assertEquals(5, leftoverDao.getLeftoverById("lf")!!.portions)
        assertEquals(5, leftoverDao.getLeftoverById("lf")!!.initialPortions)

        assertTrue(service.setLeftoverPortions("lf", 2) is DomainResult.Success)
        assertEquals(2, leftoverDao.getLeftoverById("lf")!!.portions)

        assertTrue(service.setLeftoverPortions("lf", 0) is DomainResult.Success)
        assertEquals(com.example.chatgpt_mealplanner.core.model.LeftoverStatus.CONSUMED, leftoverDao.getLeftoverById("lf")!!.status)
        assertTrue(service.setLeftoverPortions("missing", 1) is DomainResult.Failure)
    }
}
