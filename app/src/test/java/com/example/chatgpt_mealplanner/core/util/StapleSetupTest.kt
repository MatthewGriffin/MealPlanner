package com.example.chatgpt_mealplanner.core.util

import com.example.chatgpt_mealplanner.core.model.FoodCategory
import com.example.chatgpt_mealplanner.core.model.InventoryItem
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import com.example.chatgpt_mealplanner.core.model.StapleRuleMode
import com.example.chatgpt_mealplanner.core.model.StorageLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class StapleSetupTest {
    private val milk = InventoryItem(
        id = "m", canonicalName = "milk", displayName = "Milk", category = FoodCategory.FRIDGE,
        storageLocation = StorageLocation.FRIDGE, quantity = 2.0, quantityUnit = QuantityUnit.LITRE
    )

    @Test fun aNewStapleStartsFromSuggestedValuesForItsUnit() {
        val draft = StapleSetup.draftFor(milk, emptyList())
        assertEquals("m", draft.itemId)
        assertEquals("item_m", draft.rule.canonicalIngredientId)
        assertEquals(StapleForm("Milk", StapleRuleMode.QUANTITY, QuantityUnit.LITRE, "0.2", "1"), StapleSetup.formOf(draft.rule))
    }

    @Test fun anItemsOldRuleKeepsItsSettings() {
        val old = StapleSetup.suggested(QuantityUnit.LITRE, "Milk", "item_m").copy(enabled = false, targetQuantity = 4.0)
        val draft = StapleSetup.draftFor(milk, listOf(old))
        assertEquals(old.id, draft.rule.id)
        assertEquals(4.0, draft.rule.targetQuantity!!, 0.001)
    }

    @Test fun aRuleTypedByNameIsTakenOverWhenTheItemIsMarked() {
        val named = StapleSetup.newByName().rule.copy(displayName = "milk", targetPackCount = 6)
        val draft = StapleSetup.draftFor(milk, listOf(named))
        assertEquals(named.id, draft.replacesRuleId)
        assertEquals("item_m", draft.rule.canonicalIngredientId)
        assertEquals(6, draft.rule.targetPackCount)
    }

    @Test fun switchingHowItIsTrackedNeverLeavesAUnitThatDoesNotFit() {
        val litres = StapleSetup.draftFor(milk, emptyList())
        val toPacks = StapleSetup.switchMode(StapleSetup.formOf(litres.rule), StapleRuleMode.PACK_COUNT).copy(threshold = "1", target = "3")
        assertEquals(QuantityUnit.PACK, StapleSetup.apply(litres.rule, toPacks).targetUnit)

        val packs = StapleSetup.newByName().rule
        val toAmount = StapleSetup.switchMode(StapleSetup.formOf(packs), StapleRuleMode.QUANTITY)
        assertEquals(QuantityUnit.GRAM, toAmount.unit)
        assertEquals("", toAmount.threshold)
    }

    @Test fun aPackRuleKeepsACountingUnitItAlreadyHad() {
        val tins = StapleSetup.suggested(QuantityUnit.TIN, "Beans", "x")
        assertEquals(QuantityUnit.TIN, StapleSetup.apply(tins, StapleSetup.formOf(tins).copy(name = "Beans")).targetUnit)
    }

    @Test fun theFormIsCheckedAndApplied() {
        val form = StapleForm("Rice", StapleRuleMode.QUANTITY, QuantityUnit.GRAM, "250", "1000")
        assertNull(StapleSetup.problem(form))
        assertNotNull(StapleSetup.problem(form.copy(name = " ")))
        assertNotNull(StapleSetup.problem(form.copy(target = "250")))
        assertNotNull(StapleSetup.problem(form.copy(threshold = "-1")))
        assertNotNull(StapleSetup.problem(form.copy(mode = StapleRuleMode.PACK_COUNT, threshold = "1.5")))
        val rule = StapleSetup.apply(StapleSetup.newByName().rule, form)
        assertEquals(250.0, rule.thresholdQuantity!!, 0.001)
        assertEquals(QuantityUnit.GRAM, rule.targetUnit)
        assertNull(rule.targetPackCount)
    }
}
