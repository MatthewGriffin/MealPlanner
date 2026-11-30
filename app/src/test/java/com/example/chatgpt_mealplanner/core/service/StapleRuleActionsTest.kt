package com.example.chatgpt_mealplanner.core.service

import com.example.chatgpt_mealplanner.core.database.entity.toDomainModel
import com.example.chatgpt_mealplanner.core.database.entity.toEntity
import com.example.chatgpt_mealplanner.core.model.DomainResult
import com.example.chatgpt_mealplanner.core.model.FoodCategory
import com.example.chatgpt_mealplanner.core.model.InventoryItem
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import com.example.chatgpt_mealplanner.core.model.StapleRuleMode
import com.example.chatgpt_mealplanner.core.model.StorageLocation
import com.example.chatgpt_mealplanner.core.repository.StapleRuleRepositoryImpl
import com.example.chatgpt_mealplanner.core.util.StapleForm
import com.example.chatgpt_mealplanner.core.util.StapleSetup
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StapleRuleActionsTest {
    private val inventoryDao = FakeInventoryDao()
    private val ruleDao = FakeStapleRuleDao()
    private val shoppingDao = FakeShoppingDao()
    private val mealDao = FakeMealDao()
    private val runner = FakeTransactionRunner()
    private val inventory = InventoryDomainServiceImpl(
        inventoryDao = inventoryDao, inventoryBarcodeDao = FakeInventoryBarcodeDao(), transactionDao = FakeTransactionDao(),
        stapleRuleDao = ruleDao, transactionRunner = runner
    )
    private val actions = StapleRuleActions(StapleRuleRepositoryImpl(ruleDao), inventory)
    private val shopping = ShoppingDomainServiceImpl(
        shoppingDao = shoppingDao, mealDao = mealDao, inventoryDao = inventoryDao, stapleRuleDao = ruleDao, transactionRunner = runner
    )

    private fun item(quantity: Double, unit: QuantityUnit) = InventoryItem(
        id = "i", canonicalName = "milk", displayName = "Milk", category = FoodCategory.FRIDGE,
        storageLocation = StorageLocation.FRIDGE, quantity = quantity, quantityUnit = unit
    )

    private suspend fun stored() = inventoryDao.getAllItemsSync().single().toDomainModel()
    private suspend fun needed() = (shopping.calculateShoppingRequirements(null, null) as DomainResult.Success).value

    private suspend fun mark(held: InventoryItem, form: StapleForm) {
        inventoryDao.insertItem(held.toEntity())
        val result = actions.save(StapleSetup.draftFor(held, emptyList()), form)
        assertTrue("$result", result is DomainResult.Success)
    }

    @Test
    fun savingMarksTheItemAndKeepsOneRuleWithTheUsersValuesAndDeletingUndoesBoth() = runTest {
        mark(item(2.0, QuantityUnit.LITRE), StapleForm("Milk", StapleRuleMode.QUANTITY, QuantityUnit.LITRE, "1", "4"))

        val rule = ruleDao.getAllRulesSync().single()
        assertEquals("item_i", rule.canonicalIngredientId)
        assertEquals(1.0, rule.thresholdQuantity!!, 0.001)
        assertEquals(4.0, rule.targetQuantity!!, 0.001)
        assertTrue(stored().staple)

        actions.delete(rule.id, rule.canonicalIngredientId, listOf(stored()))
        assertTrue(ruleDao.getAllRulesSync().isEmpty())
        assertFalse(stored().staple)
    }

    @Test
    fun aRuleInGramsSeesAKilogramInStock() = runTest {
        mark(item(1.0, QuantityUnit.KILOGRAM), StapleForm("Milk", StapleRuleMode.QUANTITY, QuantityUnit.GRAM, "200", "500"))
        assertTrue("${needed()}", needed().isEmpty())
    }

    @Test
    fun packsAreNotCountedAsLitres() = runTest {
        mark(item(2.0, QuantityUnit.PACK), StapleForm("Milk", StapleRuleMode.QUANTITY, QuantityUnit.LITRE, "1", "4"))
        val line = needed().single().item
        assertEquals(4.0, line.suggestedPurchaseQuantity!!, 0.001)
        assertTrue(line.quantityUncertain)
    }

    @Test
    fun threePacksRecordedAsAQuantityCountAsThree() = runTest {
        mark(item(3.0, QuantityUnit.PACK), StapleForm("Milk", StapleRuleMode.PACK_COUNT, QuantityUnit.PACK, "1", "4"))
        assertTrue("${needed()}", needed().isEmpty())
    }
}
