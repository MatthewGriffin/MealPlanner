package com.example.chatgpt_mealplanner.core.ai.context

import com.example.chatgpt_mealplanner.core.ai.pending.PendingMutationStore
import com.example.chatgpt_mealplanner.core.ai.proposal.ActiveProposalStore
import com.example.chatgpt_mealplanner.core.database.entity.KitInstructionEntity
import com.example.chatgpt_mealplanner.core.database.entity.normalizeKitName
import com.example.chatgpt_mealplanner.core.database.entity.toEntity
import com.example.chatgpt_mealplanner.core.model.FoodCategory
import com.example.chatgpt_mealplanner.core.model.InventoryItem
import com.example.chatgpt_mealplanner.core.model.StorageLocation
import com.example.chatgpt_mealplanner.core.service.FakeChatDao
import com.example.chatgpt_mealplanner.core.service.FakeInventoryDao
import com.example.chatgpt_mealplanner.core.service.FakeKitInstructionDao
import com.example.chatgpt_mealplanner.core.service.FakeLeftoverDao
import com.example.chatgpt_mealplanner.core.service.FakeMealDao
import com.example.chatgpt_mealplanner.core.service.FakeShoppingDao
import com.example.chatgpt_mealplanner.core.util.LeftoverMeals
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AiContextItemDetailsTest {

    private fun item(name: String, brand: String? = null, notes: String? = null, category: FoodCategory = FoodCategory.SAUCES_CONDIMENTS) =
        InventoryItem(canonicalName = name.lowercase(), displayName = name, brand = brand, notes = notes, category = category, storageLocation = StorageLocation.PANTRY)

    private fun payload(items: List<InventoryItem>, saved: List<KitInstructionEntity> = emptyList()) = runBlocking {
        val inventory = FakeInventoryDao()
        items.forEach { inventory.insertItem(it.toEntity()) }
        val kits = FakeKitInstructionDao()
        val chat = FakeChatDao()
        saved.forEach { kits.upsert(it) }
        AiContextBuilder(
            inventoryDao = inventory,
            mealDao = FakeMealDao(),
            leftoverDao = FakeLeftoverDao(),
            shoppingDao = FakeShoppingDao(),
            activeProposalStore = ActiveProposalStore(chat),
            pendingMutationStore = PendingMutationStore(chat),
            kitInstructionDao = kits
        ).buildContextPayload().usableInventory.associateBy { it.displayName }
    }

    private fun saved(name: String, text: String) =
        KitInstructionEntity(normalizeKitName(name), name, text, "PHOTO", null, 1L, 1L)

    @Test
    fun theAssistantIsToldTheBrandAndNote() {
        val inv = payload(listOf(item("Tomato ketchup", brand = "Heinz", notes = "opened in March"), item("Soy sauce")))
        assertEquals("Heinz", inv.getValue("Tomato ketchup").brand)
        assertEquals("opened in March", inv.getValue("Tomato ketchup").notes)
        assertNull("no brand must stay empty so the assistant doesn't invent one", inv.getValue("Soy sauce").brand)
    }

    @Test
    fun leftoverMarkersAreNotSentAsNotes() {
        val inv = payload(listOf(item("Chilli", notes = LeftoverMeals.noteFor("meal-1"))))
        assertNull(inv.getValue("Chilli").notes)
    }

    @Test
    fun savedDetailsAttachToTheExactItemOnly() {
        val inv = payload(
            listOf(item("Diavolillo"), item("Olive oil"), item("Oil")),
            listOf(saved("Diavolillo", "Spicy cured Spanish sausage. Ingredients: pork, paprika, salt."), saved("Olive oil", "Extra virgin."))
        )
        assertEquals("Spicy cured Spanish sausage. Ingredients: pork, paprika, salt.", inv.getValue("Diavolillo").savedDetails)
        assertEquals("Extra virgin.", inv.getValue("Olive oil").savedDetails)
        assertNull("'Oil' must not pick up the details of 'Olive oil'", inv.getValue("Oil").savedDetails)
    }

    @Test
    fun leftoversComeFromThePantryItems() = runBlocking {
        val inventory = FakeInventoryDao()
        val chat = FakeChatDao()
        inventory.insertItem(item("Leftover Chilli", notes = LeftoverMeals.noteFor("m1")).copy(quantity = 2.0, useByDate = "2026-12-05").toEntity())
        inventory.insertItem(item("Leftover Curry", notes = LeftoverMeals.noteFor("m2")).copy(status = com.example.chatgpt_mealplanner.core.model.ItemStatus.OUT).toEntity())
        val ctx = AiContextBuilder(
            inventoryDao = inventory, mealDao = FakeMealDao(), leftoverDao = FakeLeftoverDao(), shoppingDao = FakeShoppingDao(),
            activeProposalStore = ActiveProposalStore(chat), pendingMutationStore = PendingMutationStore(chat)
        ).buildContextPayload()
        val l = ctx.availableLeftovers.single()
        assertEquals("Chilli", l.name)
        assertEquals(2, l.portions)
        assertEquals("2026-12-05", l.useByDate)
    }
}
