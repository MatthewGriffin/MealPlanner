package com.example.chatgpt_mealplanner.core.service

import com.example.chatgpt_mealplanner.core.database.DatabaseTransactionRunner
import com.example.chatgpt_mealplanner.core.database.dao.InventoryDao
import com.example.chatgpt_mealplanner.core.database.dao.MealDao
import com.example.chatgpt_mealplanner.core.database.dao.ShoppingDao
import com.example.chatgpt_mealplanner.core.database.dao.StapleRuleDao
import com.example.chatgpt_mealplanner.core.database.entity.ShoppingListEntity
import com.example.chatgpt_mealplanner.core.database.entity.ShoppingListItemEntity
import com.example.chatgpt_mealplanner.core.database.entity.ShoppingRequirementSourceEntity
import com.example.chatgpt_mealplanner.core.database.entity.toDomainModel
import com.example.chatgpt_mealplanner.core.database.entity.toEntity
import com.example.chatgpt_mealplanner.core.model.DomainError
import com.example.chatgpt_mealplanner.core.model.DomainResult
import com.example.chatgpt_mealplanner.core.model.ItemStatus
import com.example.chatgpt_mealplanner.core.model.QuantityConfidence
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import com.example.chatgpt_mealplanner.core.model.RequirementConfidence
import com.example.chatgpt_mealplanner.core.model.ShoppingItemStatus
import com.example.chatgpt_mealplanner.core.model.ShoppingListItem
import com.example.chatgpt_mealplanner.core.model.ShoppingListItemWithSources
import com.example.chatgpt_mealplanner.core.model.ShoppingListWithItems
import com.example.chatgpt_mealplanner.core.model.ShoppingListStatus
import com.example.chatgpt_mealplanner.core.model.ShoppingPriority
import com.example.chatgpt_mealplanner.core.model.ShoppingRequirementSource
import com.example.chatgpt_mealplanner.core.model.ShoppingSourceType
import com.example.chatgpt_mealplanner.core.model.StapleRuleMode
import com.example.chatgpt_mealplanner.core.model.WasteRisk
import com.example.chatgpt_mealplanner.core.util.FreshnessPlanner
import com.example.chatgpt_mealplanner.core.util.UnitConverter
import kotlinx.coroutines.flow.first
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ShoppingDomainServiceImpl @Inject constructor(
    private val shoppingDao: ShoppingDao,
    private val mealDao: MealDao,
    private val inventoryDao: InventoryDao,
    private val stapleRuleDao: StapleRuleDao,
    private val transactionRunner: DatabaseTransactionRunner,
    private val appRoleResolver: com.example.chatgpt_mealplanner.core.sync.AppRoleResolver? = null,
    private val changeQueue: com.example.chatgpt_mealplanner.core.shopping.ShoppingChangeQueue? = null
) : ShoppingDomainService {

    private fun isFollower() = appRoleResolver?.isFollower() == true

    /** The name shown as who asked for an item: this phone's model on a follower, "Main phone" on Main. */
    private fun requesterName(): String =
        if (isFollower()) (android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "A follower phone") else "Main phone"

    /** A follower keeps what it did to a hand-added item until Main confirms it. */
    private fun queueForMain(change: com.example.chatgpt_mealplanner.sync.contract.ShoppingChangeDto) {
        if (isFollower()) changeQueue?.record(change)
    }

    override suspend fun calculateShoppingRequirements(
        startDate: String?,
        endDate: String?
    ): DomainResult<List<ShoppingListItemWithSources>> {
        val todayStr = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE)
        val today = java.time.LocalDate.now()
        val effectiveStartDate = startDate ?: todayStr
        val effectiveEndDate = endDate ?: "2099-12-31"

        val inRange = mealDao.getUpcomingPlannedMeals(effectiveStartDate, effectiveEndDate)
        // A part whose make-ahead day has passed without being cooked is still needed for its meal.
        val ids = inRange.map { it.meal.id }.toSet()
        val overdueParts = mealDao.getUpcomingPlannedMeals("2000-01-01", "2099-12-31")
            .filter { it.meal.date < effectiveStartDate && it.meal.parentMealId in ids }
        val plannedMeals = inRange + overdueParts

        val allIngredientsWithMeals = plannedMeals
            // A "Leftovers" day eats portions already cooked and in the pantry: nothing to buy for it.
            .filterNot { com.example.chatgpt_mealplanner.core.util.LeftoverMeals.sourceMealId(it.meal.notes) != null || it.meal.title.startsWith("Leftovers:", ignoreCase = true) }
            .flatMap { mealWithIngs ->
            val mealDomain = mealWithIngs.meal.toDomainModel()
            mealWithIngs.ingredients.map { ingEntity ->
                Pair(mealDomain, ingEntity.toDomainModel())
            }
        }

        // Ingredient rows without a canonical ID still need to aggregate across meals.
        // Using the meal-ingredient row ID here made every unresolved ingredient its own
        // shopping-list line, even when several meals all required "garlic cloves".
        val groupedIngredients = mutableMapOf<String, MutableList<Pair<com.example.chatgpt_mealplanner.core.model.Meal, com.example.chatgpt_mealplanner.core.model.MealIngredient>>>()
        allIngredientsWithMeals.forEach { (meal, ing) ->
            val canonicalId = ing.canonicalIngredientId?.trim()?.takeIf { it.isNotEmpty() }
            val key = canonicalId?.let { "canonical:${it.lowercase()}" }
                ?: "name:${normalizeIngredientGroupingName(ing.displayName)}"
            groupedIngredients.getOrPut(key) { mutableListOf() }.add(Pair(meal, ing))
        }

        val enabledStapleRules = stapleRuleDao.getEnabledStapleRules().map { it.toDomainModel() }
            .filter { !it.archivedByMerge }
            .associateBy { it.canonicalIngredientId }

        val allInventoryEntities = inventoryDao.getAllItems().first()
        val allInventoryItems = allInventoryEntities.map { it.toDomainModel() }

        val calculatedItems = mutableListOf<ShoppingListItemWithSources>()

        groupedIngredients.forEach { (_, mealIngPairs) ->
            val firstIng = mealIngPairs.first().second
            val canonicalId = firstIng.canonicalIngredientId
            val displayName = firstIng.displayName
            val primaryUnit = firstIng.plannedUnit

            var totalPlannedQuantity = 0.0
            val sources = mutableListOf<ShoppingRequirementSource>()

            mealIngPairs.forEach { (meal, ing) ->
                val convertedQty = UnitConverter.convert(ing.plannedQuantity, ing.plannedUnit, primaryUnit).getOrNull()
                    ?: ing.plannedQuantity
                totalPlannedQuantity += convertedQty

                sources.add(
                    ShoppingRequirementSource(
                        id = UUID.randomUUID().toString(),
                        shoppingListItemId = "",
                        mealId = meal.id,
                        mealIngredientId = ing.id,
                        mealTitle = meal.title,
                        mealDate = meal.date,
                        requiredQuantity = convertedQty,
                        requiredUnit = primaryUnit
                    )
                )
            }

            val matchingLots = allInventoryItems.filter { lot ->
                isLotMatchingRuleOrIngredient(lot, canonicalId) ||
                    (lot.status != ItemStatus.DISCARDED && lotNameMatches(lot, displayName))
            }
            // Stock counted in packs against a recipe in grams can't be compared. The item stays on the list,
            // with a note to check, because the household may own the wrong kind or plenty of it.
            val mismatchedLots = mutableListOf<com.example.chatgpt_mealplanner.core.model.InventoryItem>()
            var stockOfUnknownQuantity = false
            val convertedLotQuantity = matchingLots.sumOf { lot ->
                val lotQty = lot.quantity ?: 0.0
                val converted = UnitConverter.convert(lotQty, lot.quantityUnit ?: primaryUnit, primaryUnit, lot.packSize, lot.packSizeUnit).getOrNull()
                if (converted == null && lotQty > 0.0) mismatchedLots += lot
                // In stock but nobody recorded how much: assume it covers the need rather than asking to buy it.
                if (lot.quantity == null && lot.status != ItemStatus.OUT && lot.status != ItemStatus.DISCARDED) stockOfUnknownQuantity = true
                converted ?: 0.0
            }
            val availableLotQuantity = if (stockOfUnknownQuantity) maxOf(convertedLotQuantity, totalPlannedQuantity) else convertedLotQuantity
            val mismatchNote = mismatchedLots.takeIf { it.isNotEmpty() }?.let { lots ->
                val have = lots.joinToString(", ") { "${it.displayName} (${formatStock(it.quantity, it.quantityUnit)})" }
                "You have $have, but this recipe needs ${primaryUnit.name.lowercase()}. Check you have enough, or that it is the right item, and fix its quantity in your pantry if needed."
            }

            val requirementConfidence = if (matchingLots.any { it.quantityConfidence == QuantityConfidence.EXACT }) {
                RequirementConfidence.EXACT
            } else {
                RequirementConfidence.APPROXIMATE
            }
            val wasteRisk = calculateWasteRisk(displayName)

            fun buildItem(batchSources: List<ShoppingRequirementSource>, batchQty: Double, ownedForBatch: Double): ShoppingListItemWithSources {
                val shortfall = batchQty - ownedForBatch
                val netRequirement = if (shortfall > 0.0) shortfall else 0.0
                val item = ShoppingListItem(
                    id = UUID.randomUUID().toString(),
                    shoppingListId = "",
                    displayName = displayName,
                    requiredQuantity = batchQty,
                    requiredUnit = primaryUnit,
                    suggestedPurchaseQuantity = netRequirement,
                    suggestedPurchaseUnit = primaryUnit,
                    reason = "Required for ${batchSources.size} planned meal(s)",
                    priority = ShoppingPriority.ESSENTIAL,
                    status = ShoppingItemStatus.NEEDED,
                    optional = shortfall <= 0.0,
                    sourceType = ShoppingSourceType.MEAL_REQUIREMENT,
                    hasMealRequirement = true,
                    hasStapleRestock = false,
                    mealShortfallQuantity = netRequirement,
                    stapleReserveTopUpQuantity = 0.0,
                    expectedFinalInventory = ownedForBatch,
                    expectedFinalInventoryUnit = primaryUnit,
                    quantityUncertain = mismatchNote != null || matchingLots.any { it.quantityConfidence == QuantityConfidence.UNKNOWN || it.quantityConfidence == QuantityConfidence.APPROXIMATE },
                    uncertaintyReason = mismatchNote ?: if (matchingLots.any { it.quantityConfidence == QuantityConfidence.UNKNOWN }) "Inventory lot quantity is unknown" else null,
                    requirementConfidence = requirementConfidence,
                    wasteRisk = wasteRisk
                )
                return ShoppingListItemWithSources(item, batchSources)
            }

            // Fresh food needed on days too far apart is bought in separate trips, so it is not
            // sitting in the fridge past its date. Stock already owned covers the earliest meals.
            val shelfLife = FreshnessPlanner.shelfLifeDays(displayName)
            val batches = if (shelfLife != null && sources.size > 1) {
                FreshnessPlanner.batchByShelfLife(sources, { parseMealDate(it.mealDate, today) }, shelfLife, today)
            } else {
                listOf(sources.toList())
            }
            // Stock that covers the plan is not shopping: only what is short goes on the list.
            if (batches.size <= 1) {
                if (totalPlannedQuantity - availableLotQuantity > 0.0) {
                    calculatedItems.add(buildItem(sources, totalPlannedQuantity, availableLotQuantity))
                }
            } else {
                var ownedLeft = availableLotQuantity
                val perBatch = batches.map { batch ->
                    val qty = batch.sumOf { it.requiredQuantity }
                    val covered = minOf(ownedLeft, qty)
                    ownedLeft -= covered
                    Triple(batch, qty, covered)
                }
                val needed = perBatch.filter { (_, qty, covered) -> qty - covered > 0.0 }
                if (needed.isNotEmpty()) {
                    needed.forEach { (batch, qty, covered) ->
                        calculatedItems.add(buildItem(batch, qty, covered))
                    }
                }
            }
        }

        // Process enabled staple rules not covered by meal requirements
        val coveredCanonicalIds = calculatedItems.mapNotNull { it.item.canonicalIngredientId }.toSet()
        enabledStapleRules.forEach { (stapleCanonicalId, stapleRule) ->
            if (stapleCanonicalId !in coveredCanonicalIds) {
                val byName = stapleCanonicalId.startsWith(com.example.chatgpt_mealplanner.core.util.StapleSetup.BY_NAME)
                val matchingLots = allInventoryItems.filter { lot ->
                    isLotMatchingRuleOrIngredient(lot, stapleCanonicalId) ||
                        (byName && lot.status != ItemStatus.DISCARDED && lot.status != ItemStatus.OUT && lotNameMatches(lot, stapleRule.displayName))
                }

                val primaryUnit = stapleRule.targetUnit ?: stapleRule.thresholdUnit ?: QuantityUnit.PACK
                // Stock that can't be put in the rule's unit isn't guessed at: the raw number would treat 2 packs as 2 litres.
                val uncomparable = mutableListOf<com.example.chatgpt_mealplanner.core.model.InventoryItem>()
                val availableLotQuantity = matchingLots.sumOf { lot ->
                    val lotQty = lot.quantity ?: 0.0
                    val converted = UnitConverter.convert(lotQty, lot.quantityUnit ?: primaryUnit, primaryUnit, lot.packSize, lot.packSizeUnit).getOrNull()
                    if (converted == null && lotQty > 0.0 && lot.status != ItemStatus.OUT) uncomparable += lot
                    converted ?: 0.0
                }
                val stapleNote = uncomparable.takeIf { it.isNotEmpty() && stapleRule.mode != StapleRuleMode.PACK_COUNT }?.let { lots ->
                    val have = lots.joinToString(", ") { "${it.displayName} (${formatStock(it.quantity, it.quantityUnit)})" }
                    "You have $have, which can't be compared with this staple's ${primaryUnit.name.lowercase()}. Check you have enough, or change the staple rule's unit."
                }

                var shouldRestock = false
                var deficit = 0.0

                if (stapleRule.mode == StapleRuleMode.PACK_COUNT) {
                    val totalPacks = matchingLots.sumOf(::packsHeld)
                    val threshPacks = stapleRule.thresholdPackCount ?: 1
                    val targetPacks = stapleRule.targetPackCount ?: threshPacks

                    if (totalPacks <= threshPacks) {
                        val packDeficitPacks = (targetPacks - totalPacks).coerceAtLeast(1)
                        shouldRestock = true
                        deficit = packDeficitPacks.toDouble()
                    }
                } else {
                    val threshQty = stapleRule.thresholdQuantity ?: 0.0
                    val targetQty = stapleRule.targetQuantity ?: threshQty
                    if (availableLotQuantity <= threshQty) {
                        shouldRestock = true
                        deficit = (targetQty - availableLotQuantity).coerceAtLeast(0.0)
                    }
                }

                if (shouldRestock && deficit > 0.0) {
                    val wasteRisk = calculateWasteRisk(stapleRule.displayName)
                    val item = ShoppingListItem(
                        id = UUID.randomUUID().toString(),
                        shoppingListId = "",
                        displayName = stapleRule.displayName,
                        requiredQuantity = deficit,
                        requiredUnit = primaryUnit,
                        suggestedPurchaseQuantity = deficit,
                        suggestedPurchaseUnit = primaryUnit,
                        reason = "Staple reserve restock rule",
                        priority = ShoppingPriority.ESSENTIAL,
                        status = ShoppingItemStatus.NEEDED,
                        optional = false,
                        sourceType = ShoppingSourceType.STAPLE_RESTOCK,
                        hasMealRequirement = false,
                        hasStapleRestock = true,
                        mealShortfallQuantity = 0.0,
                        stapleReserveTopUpQuantity = deficit,
                        expectedFinalInventory = availableLotQuantity,
                        expectedFinalInventoryUnit = primaryUnit,
                        quantityUncertain = stapleNote != null,
                        uncertaintyReason = stapleNote,
                        requirementConfidence = if (stapleNote != null) RequirementConfidence.APPROXIMATE else RequirementConfidence.EXACT,
                        wasteRisk = wasteRisk
                    )
                    calculatedItems.add(ShoppingListItemWithSources(item, emptyList()))
                }
            }
        }

        return DomainResult.Success(calculatedItems)
    }

    override suspend fun generateOrRegenerateShoppingList(
        listName: String,
        startDate: String?,
        endDate: String?
    ): DomainResult<ShoppingListWithItems> = transactionRunner.runInDomainTransaction {
        val activeList = shoppingDao.getActiveShoppingList()
        val listId = activeList?.id ?: UUID.randomUUID().toString()

        if (activeList == null) {
            val newList = ShoppingListEntity(
                id = listId,
                name = listName,
                startDate = startDate,
                endDate = endDate,
                status = ShoppingListStatus.ACTIVE,
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis()
            )
            shoppingDao.insertShoppingList(newList)
        }

        val requirementsResult = calculateShoppingRequirements(startDate, endDate)
        if (requirementsResult is DomainResult.Failure) {
            return@runInDomainTransaction requirementsResult
        }

        val calculated = (requirementsResult as DomainResult.Success).value

        shoppingDao.deleteGeneratedItemsForList(listId)

        val newItemsToInsert = mutableListOf<ShoppingListItemEntity>()
        val newSourcesToInsert = mutableListOf<ShoppingRequirementSourceEntity>()

        calculated.forEach { calculatedWithSources ->
            val newItem = calculatedWithSources.item.copy(shoppingListId = listId)
            newItemsToInsert.add(newItem.toEntity())

            calculatedWithSources.sources.forEach { source ->
                newSourcesToInsert.add(source.copy(shoppingListItemId = newItem.id).toEntity())
            }
        }

        shoppingDao.insertShoppingListItems(newItemsToInsert)
        shoppingDao.insertRequirementSources(newSourcesToInsert)

        val updatedListWithItems = shoppingDao.getShoppingListWithItems(listId)
            ?: return@runInDomainTransaction DomainResult.Failure(DomainError.TransactionFailed("Failed to fetch generated list"))

        DomainResult.Success(updatedListWithItems.toDomainModel())
    }

    override suspend fun addManualShoppingItem(
        shoppingListId: String,
        displayName: String,
        quantity: Double?,
        unit: QuantityUnit?,
        notes: String?,
        itemId: String?
    ): DomainResult<ShoppingListItem> {
        val id = itemId ?: UUID.randomUUID().toString()
        shoppingDao.getShoppingListItemById(id)?.let { return DomainResult.Success(it.toDomainModel()) }
        val requester = requesterName()
        val entity = com.example.chatgpt_mealplanner.core.shopping.ShoppingChangeApplier.newManualItem(
            id, shoppingListId, displayName.trim(), quantity, unit, notes, requester, System.currentTimeMillis()
        )
        shoppingDao.insertShoppingListItem(entity)
        queueForMain(
            com.example.chatgpt_mealplanner.core.shopping.ShoppingChangeQueue.newChange(
                com.example.chatgpt_mealplanner.sync.contract.ShoppingChangeKind.ADD, id, displayName = entity.displayName,
                quantity = quantity, unit = unit?.name, reason = entity.reason, requestedBy = requester
            )
        )
        return DomainResult.Success(entity.toDomainModel())
    }

    override suspend fun updateManualItem(
        itemId: String,
        displayName: String?,
        quantity: Double?,
        unit: QuantityUnit?,
        reason: String?
    ): DomainResult<Unit> {
        val existing = shoppingDao.getShoppingListItemById(itemId)
            ?: return DomainResult.Failure(DomainError.TransactionFailed("That item is no longer on the list."))
        if (existing.sourceType != ShoppingSourceType.MANUAL) {
            return DomainResult.Failure(DomainError.TransactionFailed("Only items you added by hand can be edited."))
        }
        val newName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: existing.displayName
        val newUnit = unit ?: existing.requiredUnit
        val newReason = reason?.trim()?.let { if (it.isEmpty()) com.example.chatgpt_mealplanner.core.shopping.ShoppingChangeApplier.DEFAULT_REASON else it } ?: existing.reason
        shoppingDao.insertShoppingListItem(
            existing.copy(
                displayName = newName,
                requiredQuantity = quantity ?: existing.requiredQuantity, requiredUnit = newUnit,
                suggestedPurchaseQuantity = quantity ?: existing.suggestedPurchaseQuantity, suggestedPurchaseUnit = newUnit,
                reason = newReason, updatedAt = System.currentTimeMillis()
            )
        )
        queueForMain(
            com.example.chatgpt_mealplanner.core.shopping.ShoppingChangeQueue.newChange(
                com.example.chatgpt_mealplanner.sync.contract.ShoppingChangeKind.EDIT, itemId, displayName = newName,
                quantity = quantity, unit = unit?.name, reason = newReason
            )
        )
        return DomainResult.Success(Unit)
    }

    override suspend fun updateItemStatus(
        itemId: String,
        status: ShoppingItemStatus
    ): DomainResult<Unit> {
        shoppingDao.updateItemStatus(itemId, status.name)
        if (shoppingDao.getShoppingListItemById(itemId)?.sourceType == ShoppingSourceType.MANUAL) {
            queueForMain(
                com.example.chatgpt_mealplanner.core.shopping.ShoppingChangeQueue.newChange(
                    com.example.chatgpt_mealplanner.sync.contract.ShoppingChangeKind.SET_STATUS, itemId, status = status.name
                )
            )
        }
        return DomainResult.Success(Unit)
    }

    override suspend fun removeShoppingItem(itemId: String): DomainResult<Unit> {
        val wasManual = shoppingDao.getShoppingListItemById(itemId)?.sourceType == ShoppingSourceType.MANUAL
        shoppingDao.deleteShoppingListItem(itemId)
        if (wasManual) {
            queueForMain(
                com.example.chatgpt_mealplanner.core.shopping.ShoppingChangeQueue.newChange(
                    com.example.chatgpt_mealplanner.sync.contract.ShoppingChangeKind.REMOVE, itemId
                )
            )
        }
        return DomainResult.Success(Unit)
    }

    override suspend fun getActiveShoppingList(): DomainResult<ShoppingListWithItems?> {
        val activeList = shoppingDao.getActiveShoppingList() ?: return DomainResult.Success(null)
        val listWithItems = shoppingDao.getShoppingListWithItems(activeList.id) ?: return DomainResult.Success(null)
        return DomainResult.Success(listWithItems.toDomainModel())
    }

    override suspend fun resolveInventoryLotUncertainty(
        inventoryItemId: String,
        confirmedQuantity: Double,
        unit: QuantityUnit,
        resultingConfidence: QuantityConfidence
    ): DomainResult<Unit> {
        val itemEntity = inventoryDao.getItemById(inventoryItemId)
            ?: return DomainResult.Failure(DomainError.ItemNotFound(inventoryItemId))

        val updated = itemEntity.copy(
            quantity = confirmedQuantity,
            quantityUnit = unit,
            quantityConfidence = resultingConfidence,
            status = ItemStatus.AVAILABLE,
            updatedAt = System.currentTimeMillis()
        )

        inventoryDao.updateItem(updated)
        return DomainResult.Success(Unit)
    }

    /**
     * Stable fallback identity for ingredients that have not been assigned a canonical ID.
     * This is deliberately generic: normalise harmless formatting and singular/plural
     * differences, but keep meaningful words so distinct ingredients are not combined.
     */
    private fun normalizeIngredientGroupingName(name: String): String =
        name.lowercase()
            .trim()
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")

    /** How many packs one pantry entry is, for staples counted in packs. */
    private fun packsHeld(lot: com.example.chatgpt_mealplanner.core.model.InventoryItem): Int {
        val quantity = lot.quantity
        if (lot.status == ItemStatus.OUT || lot.status == ItemStatus.DISCARDED || (quantity != null && quantity <= 0.0)) return 0
        lot.packCount?.let { return it }
        if (quantity != null && lot.packSize != null && lot.packSize > 0) return kotlin.math.ceil(quantity / lot.packSize - 1e-9).toInt()
        // "3 pack" or "6 items" is already a count. A weight with no pack size is taken to be one pack.
        val unit = lot.quantityUnit
        return if (quantity != null && unit != null && unit in UnitConverter.WHOLE_ITEMS) kotlin.math.ceil(quantity - 1e-9).toInt() else 1
    }

    private fun formatStock(quantity: Double?, unit: com.example.chatgpt_mealplanner.core.model.QuantityUnit?): String {
        val q = quantity?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: "unknown amount"
        return listOfNotNull(q, unit?.name?.lowercase()).joinToString(" ")
    }

    /** Ingredients Claude names have no canonical ID, so "dried oregano" has to find the "oregano" in stock by name. */
    private fun lotNameMatches(lot: com.example.chatgpt_mealplanner.core.model.InventoryItem, ingredientName: String): Boolean =
        com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matches(lot.displayName, ingredientName) ||
            (lot.category == com.example.chatgpt_mealplanner.core.model.FoodCategory.KITS_MIXES &&
                com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matchesKit(lot.displayName, ingredientName))

    private fun isLotMatchingRuleOrIngredient(lot: com.example.chatgpt_mealplanner.core.model.InventoryItem, canonicalId: String?): Boolean {
        if (lot.status == ItemStatus.DISCARDED || canonicalId == null) return false
        val lotCanonicalId = lot.canonicalIngredientId.takeIf { !it.isNullOrBlank() } ?: "item_${lot.id}"
        if (lotCanonicalId == canonicalId) return true
        if (lot.id == canonicalId || "item_${lot.id}" == canonicalId) return true
        if ("item_${lot.id}" == "item_$canonicalId") return true
        return false
    }

    private fun parseMealDate(value: String, fallback: java.time.LocalDate): java.time.LocalDate =
        try { java.time.LocalDate.parse(value.take(10)) } catch (_: Exception) { fallback }

    private fun calculateWasteRisk(ingredientName: String): WasteRisk {
        val lower = ingredientName.lowercase()
        return when {
            lower.contains("milk") || lower.contains("cream") || lower.contains("fish") || lower.contains("berry") -> WasteRisk.HIGH
            lower.contains("bread") || lower.contains("cheese") || lower.contains("salad") || lower.contains("chicken") -> WasteRisk.MEDIUM
            else -> WasteRisk.LOW
        }
    }
}
