package com.example.chatgpt_mealplanner.core.ai.context

import com.example.chatgpt_mealplanner.contract.AiContextPayload
import com.example.chatgpt_mealplanner.contract.InventorySummaryContextDto
import com.example.chatgpt_mealplanner.contract.LeftoverContextDto
import com.example.chatgpt_mealplanner.contract.RecentMealContextDto
import com.example.chatgpt_mealplanner.contract.ShoppingSummaryContextDto
import com.example.chatgpt_mealplanner.core.database.dao.InventoryDao
import com.example.chatgpt_mealplanner.core.database.dao.LeftoverDao
import com.example.chatgpt_mealplanner.core.database.dao.MealDao
import com.example.chatgpt_mealplanner.core.database.dao.ShoppingDao
import com.example.chatgpt_mealplanner.core.database.entity.toDomainModel
import com.example.chatgpt_mealplanner.core.model.QuantityConfidence
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
private const val MAX_KNOWN_NAMES = 200

class AiContextBuilder @Inject constructor(
    private val inventoryDao: InventoryDao,
    private val mealDao: MealDao,
    private val leftoverDao: LeftoverDao,
    private val shoppingDao: ShoppingDao,
    private val activeProposalStore: com.example.chatgpt_mealplanner.core.ai.proposal.ActiveProposalStore,
    private val pendingMutationStore: com.example.chatgpt_mealplanner.core.ai.pending.PendingMutationStore,
    private val cookingPreferences: com.example.chatgpt_mealplanner.core.repository.CookingPreferencesSource =
        com.example.chatgpt_mealplanner.core.repository.NoCookingPreferences,
    private val kitInstructionDao: com.example.chatgpt_mealplanner.core.database.dao.KitInstructionDao? = null,
    private val savedRecipeDao: com.example.chatgpt_mealplanner.core.database.dao.SavedRecipeDao? = null
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The saved packet instructions for the kits the household owns. A kit matches by name, ignoring case,
     * and also when the saved name is contained in the inventory name or the other way round, because the
     * user may call it "Fajita kit" while the packet says "Old El Paso Fajita Kit".
     */
    private suspend fun kitInstructionsFor(
        inventory: List<com.example.chatgpt_mealplanner.core.model.InventoryItem>
    ): List<com.example.chatgpt_mealplanner.contract.KitInstructionContextDto> {
        val dao = kitInstructionDao ?: return emptyList()
        val kits = inventory.filter { it.category == com.example.chatgpt_mealplanner.core.model.FoodCategory.KITS_MIXES }
        if (kits.isEmpty()) return emptyList()
        val kitNames = kits.flatMap { listOf(com.example.chatgpt_mealplanner.core.database.entity.normalizeKitName(it.displayName), com.example.chatgpt_mealplanner.core.database.entity.normalizeKitName(it.canonicalName)) }
            .filter { it.isNotEmpty() }
        return dao.getAll().filter { saved ->
            com.example.chatgpt_mealplanner.core.database.entity.savedKitMatches(kitNames, saved.normalizedName)
        }.map {
            com.example.chatgpt_mealplanner.contract.KitInstructionContextDto(kitName = it.displayName, instructions = it.instructions, source = it.source)
        }
    }

    /** Everything the household has taught the assistant about an item, keyed by the normalised name. */
    private suspend fun savedItemDetails(): Map<String, String> =
        kitInstructionDao?.getAll().orEmpty().associate { it.normalizedName to it.instructions.take(MAX_DETAIL_CHARS) }

    /** Saved details match an item by its exact name (display or canonical): a loose match would give "oil" the details of "olive oil". */
    private fun savedDetailsFor(item: com.example.chatgpt_mealplanner.core.model.InventoryItem, saved: Map<String, String>): String? {
        if (saved.isEmpty()) return null
        val names = listOf(item.displayName, item.canonicalName).map { com.example.chatgpt_mealplanner.core.database.entity.normalizeKitName(it) }
        return names.firstNotNullOfOrNull { saved[it] }
    }

    private fun line(ing: com.example.chatgpt_mealplanner.core.database.entity.MealIngredientEntity) =
        "${com.example.chatgpt_mealplanner.core.util.formatQuantityNumber(ing.plannedQuantity)} ${ing.plannedUnit.name.lowercase()} ${ing.displayName}"

    suspend fun buildContextPayload(conversationId: String = ""): AiContextPayload {
        val today = LocalDate.now()
        val todayStr = today.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val dayOfWeek = today.dayOfWeek.name

        val fourteenDaysAgo = System.currentTimeMillis() - (14 * 24 * 60 * 60 * 1000L)
        val recentCookedEntities = mealDao.getRecentCookedMeals(fourteenDaysAgo)
        // A part of a bigger meal is not a meal eaten of its own.
        val recentCookedDtos = recentCookedEntities.filter { it.meal.parentMealId == null }.map {
            RecentMealContextDto(
                id = it.meal.id,
                title = it.meal.title,
                date = it.meal.date,
                status = it.meal.status.name,
                mealType = it.meal.mealType.name
            )
        }

        val upcomingPlannedEntities = mealDao.getUpcomingPlannedMeals(todayStr, "2099-12-31")
        // Parts are listed inside their meal, so a day made ahead doesn't read as having its own dinner.
        val mealIds = upcomingPlannedEntities.map { it.meal.id }.toSet()
        val partsByMeal = upcomingPlannedEntities.filter { it.meal.parentMealId in mealIds }.groupBy { it.meal.parentMealId }
        val upcomingPlannedDtos = upcomingPlannedEntities.filterNot { it.meal.parentMealId in mealIds }.map {
            val parts = partsByMeal[it.meal.id].orEmpty()
            RecentMealContextDto(
                id = it.meal.id,
                title = it.meal.title,
                date = it.meal.date,
                status = it.meal.status.name,
                mealType = it.meal.mealType.name,
                servings = it.meal.servings,
                parts = parts.map { part ->
                    "${part.meal.title} (made ${part.meal.date}): ${part.ingredients.filter { ing -> !ing.optional }.joinToString { ing -> line(ing) }}"
                },
                ingredients = it.ingredients.filter { ing -> !ing.optional }.map { ing -> line(ing) }
            )
        }

        // Leftovers live in the pantry as "Leftover ..." items, so eating one anywhere (a plan day, the pantry) shows here.
        val leftoverDtos = inventoryDao.getAllItems().first().map { it.toDomainModel() }
            .filter { com.example.chatgpt_mealplanner.core.util.LeftoverMeals.sourceMealId(it.notes) != null }
            .filter { it.status != com.example.chatgpt_mealplanner.core.model.ItemStatus.OUT && it.status != com.example.chatgpt_mealplanner.core.model.ItemStatus.DISCARDED }
            .map {
                LeftoverContextDto(
                    name = it.displayName.removePrefix("Leftover ").trim(),
                    portions = (it.quantity ?: 0.0).toInt(),
                    storageLocation = it.storageLocation.name,
                    useByDate = it.useByDate
                )
            }

        val usableInventoryEntities = inventoryDao.getAllItems().first()
            .map { it.toDomainModel() }
            .filter { it.status in listOf(
                com.example.chatgpt_mealplanner.core.model.ItemStatus.AVAILABLE,
                com.example.chatgpt_mealplanner.core.model.ItemStatus.LOW,
                com.example.chatgpt_mealplanner.core.model.ItemStatus.USE_SOON
            ) }
        // Items they have used up still carry the wording the household uses for them.
        val knownNames = inventoryDao.getAllItems().first().map { it.toDomainModel() }
            .filter { it.status == com.example.chatgpt_mealplanner.core.model.ItemStatus.OUT }
            .map { it.displayName }.distinct().take(MAX_KNOWN_NAMES)
        val savedDetails = savedItemDetails()
        val usableInventoryDtos = usableInventoryEntities.map {
            InventorySummaryContextDto(
                canonicalIngredientId = it.canonicalIngredientId,
                displayName = it.displayName,
                quantity = it.quantity,
                unit = it.quantityUnit?.name,
                storageLocation = it.storageLocation.name,
                isStaple = it.staple,
                status = it.status.name,
                category = it.category.name,
                brand = it.brand?.trim()?.takeIf { b -> b.isNotEmpty() },
                notes = it.notes?.trim()?.takeIf { n -> n.isNotEmpty() && com.example.chatgpt_mealplanner.core.util.LeftoverMeals.sourceMealId(n) == null }?.take(MAX_NOTE_CHARS),
                savedDetails = if (it.category == com.example.chatgpt_mealplanner.core.model.FoodCategory.KITS_MIXES) null else savedDetailsFor(it, savedDetails)
            )
        }

        val kitInstructionDtos = kitInstructionsFor(usableInventoryEntities)

        val useSoonEntities = inventoryDao.getUseSoonItems().first()
        val useSoonDtos = useSoonEntities.map {
            InventorySummaryContextDto(
                canonicalIngredientId = it.canonicalIngredientId,
                displayName = it.displayName,
                quantity = it.quantity,
                unit = it.quantityUnit?.name,
                storageLocation = it.storageLocation.name,
                isStaple = it.staple,
                status = it.status.name
            )
        }

        val lowEntities = inventoryDao.getLowStockItems().first()
        val lowDtos = lowEntities.map {
            InventorySummaryContextDto(
                canonicalIngredientId = it.canonicalIngredientId,
                displayName = it.displayName,
                quantity = it.quantity,
                unit = it.quantityUnit?.name,
                storageLocation = it.storageLocation.name,
                isStaple = it.staple,
                status = it.status.name
            )
        }

        val activeList = shoppingDao.getActiveShoppingList()
        val activeShoppingDtos = if (activeList != null) {
            val listWithItems = shoppingDao.getShoppingListWithItems(activeList.id)
            listWithItems?.items?.map {
                val item = it.item.toDomainModel()
                ShoppingSummaryContextDto(
                    displayName = item.displayName,
                    quantity = item.suggestedPurchaseQuantity ?: item.requiredQuantity,
                    unit = item.suggestedPurchaseUnit?.name ?: item.requiredUnit?.name,
                    priority = item.priority.name
                )
            } ?: emptyList()
        } else {
            emptyList()
        }

        val activeProposal = if (conversationId.isNotBlank()) activeProposalStore.getActiveProposal(conversationId) else null
        val pendingMutation = if (conversationId.isNotBlank()) pendingMutationStore.getPendingMutation(conversationId) else null
        val pendingTitle = (pendingMutation as? com.example.chatgpt_mealplanner.core.ai.pending.PendingAiMutation.AddPlannedMeal)?.title

        val preferences = cookingPreferences.current()
        // The newest rating of a title counts, because a meal can be saved and rated more than once.
        val ratings = mealDao.getRatedMealTitles(MAX_RATINGS_READ).distinctBy { it.title.trim().lowercase() }
        fun ratedTitles(rating: com.example.chatgpt_mealplanner.core.model.MealRating) =
            ratings.filter { it.rating == rating }.map { it.title }.take(MAX_RATED_TITLES_SENT)

        return AiContextPayload(
            currentDate = todayStr,
            dayOfWeek = dayOfWeek,
            householdSize = preferences.householdSize,
            preferences = preferences,
            recentCookedMeals = recentCookedDtos,
            upcomingPlannedMeals = upcomingPlannedDtos,
            availableLeftovers = leftoverDtos,
            useSoonItems = useSoonDtos,
            usableInventory = usableInventoryDtos,
            knownIngredientNames = knownNames,
            kitInstructions = kitInstructionDtos,
            savedRecipes = savedRecipeDao?.getAll().orEmpty().map { com.example.chatgpt_mealplanner.contract.SavedRecipeContextDto(it.title, it.servings, it.source, it.category) },
            lowStockStaples = lowDtos,
            activeShoppingList = activeShoppingDtos,
            activeProposalTitle = activeProposal?.title,
            pendingMutationTitle = pendingTitle,
            likedMeals = ratedTitles(com.example.chatgpt_mealplanner.core.model.MealRating.UP),
            dislikedMeals = ratedTitles(com.example.chatgpt_mealplanner.core.model.MealRating.DOWN)
        )
    }

    private companion object {
        const val MAX_NOTE_CHARS = 200
        const val MAX_DETAIL_CHARS = 1200
        const val MAX_RATINGS_READ = 200
        const val MAX_RATED_TITLES_SENT = 15
    }

    suspend fun buildContextPayloadJson(conversationId: String = ""): String {
        return json.encodeToString(buildContextPayload(conversationId))
    }
}
