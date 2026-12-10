package com.example.chatgpt_mealplanner.core.service

import com.example.chatgpt_mealplanner.core.database.DatabaseTransactionRunner
import com.example.chatgpt_mealplanner.core.notification.AppNotificationManager
import com.example.chatgpt_mealplanner.core.database.dao.InventoryDao
import com.example.chatgpt_mealplanner.core.database.dao.MealChangeRequestDao
import com.example.chatgpt_mealplanner.core.database.dao.LeftoverDao
import com.example.chatgpt_mealplanner.core.util.LeftoverMeals
import com.example.chatgpt_mealplanner.core.model.FoodCategory
import com.example.chatgpt_mealplanner.core.model.InventoryItem
import com.example.chatgpt_mealplanner.core.model.ItemStatus
import com.example.chatgpt_mealplanner.core.model.QuantityConfidence
import com.example.chatgpt_mealplanner.core.database.dao.MealDao
import com.example.chatgpt_mealplanner.core.database.dao.TransactionDao
import com.example.chatgpt_mealplanner.core.database.entity.InventoryItemEntity
import com.example.chatgpt_mealplanner.core.database.entity.InventoryTransactionEntity
import com.example.chatgpt_mealplanner.core.database.entity.LeftoverEntity
import com.example.chatgpt_mealplanner.core.database.entity.toDomainModel
import com.example.chatgpt_mealplanner.core.database.entity.toEntity
import com.example.chatgpt_mealplanner.core.database.dao.CanonicalSyncDao
import com.example.chatgpt_mealplanner.core.database.entity.CanonicalSyncOperationEntity
import com.example.chatgpt_mealplanner.core.database.entity.CanonicalSyncSequenceEntity
import com.example.chatgpt_mealplanner.core.model.ActualIngredientOverride
import com.example.chatgpt_mealplanner.core.sync.AppRole
import com.example.chatgpt_mealplanner.core.sync.AppRoleResolver
import com.example.chatgpt_mealplanner.core.sync.HouseholdIdentityManager
import com.example.chatgpt_mealplanner.sync.contract.SetQuantityPayloadDto
import com.example.chatgpt_mealplanner.sync.contract.UpdateMealChangeRequestStatusPayloadDto
import com.example.chatgpt_mealplanner.sync.contract.SYNC_PROTOCOL_VERSION
import com.example.chatgpt_mealplanner.sync.contract.SyncOperationStatus
import com.example.chatgpt_mealplanner.sync.contract.SyncOperationType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.example.chatgpt_mealplanner.core.model.DomainError
import com.example.chatgpt_mealplanner.core.model.DomainResult
import com.example.chatgpt_mealplanner.core.model.IngredientSubstitution
import com.example.chatgpt_mealplanner.core.model.LeftoverStatus
import com.example.chatgpt_mealplanner.core.model.Meal
import com.example.chatgpt_mealplanner.core.model.MealIngredient
import com.example.chatgpt_mealplanner.core.model.MealStatus
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import com.example.chatgpt_mealplanner.core.model.StorageLocation
import com.example.chatgpt_mealplanner.core.model.TransactionType
import com.example.chatgpt_mealplanner.core.util.UnitConverter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

class TransactionAbortException(val domainError: DomainError) : RuntimeException()

suspend fun <T> DatabaseTransactionRunner.runInDomainTransaction(
    block: suspend () -> DomainResult<T>
): DomainResult<T> {
    return try {
        runInTransaction {
            when (val result = block()) {
                is DomainResult.Success -> result
                is DomainResult.Failure -> throw TransactionAbortException(result.error)
            }
        }
    } catch (e: TransactionAbortException) {
        DomainResult.Failure(e.domainError)
    }
}

@Singleton
class MealDomainServiceImpl @Inject constructor(
    private val mealDao: MealDao,
    private val inventoryDao: InventoryDao,
    private val transactionDao: TransactionDao,
    private val leftoverDao: LeftoverDao,
    private val transactionRunner: DatabaseTransactionRunner,
    private val appRoleResolver: AppRoleResolver? = null,
    private val canonicalSyncDao: CanonicalSyncDao? = null,
    private val householdIdentityManager: HouseholdIdentityManager? = null,
    private val mealChangeRequestDao: MealChangeRequestDao? = null,
    private val notificationManager: AppNotificationManager? = null,
    private val inventoryDomainService: InventoryDomainService? = null
) : MealDomainService {

    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun notifyMealPlanChangedIfMain(date: String) {
        if (appRoleResolver?.getAppRoleAsync() == AppRole.MAIN) {
            notificationManager?.notifyMealPlanChanged(date, 1)
        }
    }

    override suspend fun createPlannedMeal(
        meal: Meal,
        ingredients: List<MealIngredient>
    ): DomainResult<Meal> {
        val validationError = validatePortionInvariants(meal)
        if (validationError != null) return validationError

        mealDao.insertMeal(meal.toEntity())
        mealDao.insertMealIngredients(ingredients.map { it.toEntity() })
        notifyMealPlanChangedIfMain(meal.date)
        return DomainResult.Success(meal)
    }

    override suspend fun moveMeal(
        mealId: String,
        newDate: String
    ): DomainResult<Unit> {
        val mealWithIngredients = mealDao.getMealWithIngredients(mealId)
            ?: return DomainResult.Failure(DomainError.ItemNotFound(mealId))

        val updatedMeal = mealWithIngredients.meal.toDomainModel().copy(
            date = newDate,
            updatedAt = System.currentTimeMillis()
        )
        mealDao.insertMeal(updatedMeal.toEntity())
        moveParts(mealWithIngredients.meal.toDomainModel(), updatedMeal)
        notifyMealPlanChangedIfMain(newDate)
        return DomainResult.Success(Unit)
    }

    /** The uncooked parts of a meal. */
    private suspend fun plannedParts(mealId: String): List<Meal> =
        partsOf(mealId).filter { it.status == MealStatus.PLANNED }

    override suspend fun partsOf(mealId: String): List<Meal> =
        mealDao.getAllMealsWithIngredientsSync().map { it.meal.toDomainModel() }.filter { it.parentMealId == mealId }

    /** Parts follow their meal: made the same number of days before it, for the same meal of the day. */
    private suspend fun moveParts(before: Meal, after: Meal) {
        if (before.date == after.date && before.mealType == after.mealType) return
        val days = runCatching {
            java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(before.date), java.time.LocalDate.parse(after.date))
        }.getOrDefault(0L)
        plannedParts(before.id).forEach { part ->
            // A part never lands in the past because its meal was brought forward.
            val date = runCatching {
                maxOf(java.time.LocalDate.parse(part.date).plusDays(days), minOf(java.time.LocalDate.now(), java.time.LocalDate.parse(after.date))).toString()
            }.getOrDefault(part.date)
            mealDao.updateMeal(part.copy(date = date, mealType = after.mealType, updatedAt = System.currentTimeMillis()).toEntity())
            notifyMealPlanChangedIfMain(date)
        }
    }

    override suspend fun replaceMeal(
        oldMealId: String,
        newMeal: Meal,
        newIngredients: List<MealIngredient>,
        preserveSchedule: Boolean
    ): DomainResult<Meal> = transactionRunner.runInDomainTransaction {
        val existing = mealDao.getMealWithIngredients(oldMealId)
            ?: return@runInDomainTransaction DomainResult.Failure(DomainError.ItemNotFound(oldMealId))

        if (existing.meal.status == MealStatus.COOKED) {
            return@runInDomainTransaction DomainResult.Failure(
                DomainError.TransactionFailed("Cooked meals cannot be replaced")
            )
        }

        // A rating belongs to the dish, so it survives an edit but not a different recipe.
        val sameDish = newMeal.title.trim().equals(existing.meal.title.trim(), ignoreCase = true)
        val updatedMeal = newMeal.copy(
            id = oldMealId,
            date = if (preserveSchedule) existing.meal.date else newMeal.date,
            mealType = if (preserveSchedule) existing.meal.mealType else newMeal.mealType,
            status = existing.meal.status,
            createdAt = existing.meal.createdAt,
            updatedAt = System.currentTimeMillis(),
            parentMealId = existing.meal.parentMealId,
            rating = existing.meal.rating.takeIf { sameDish },
            ratedAt = existing.meal.ratedAt.takeIf { sameDish }
        )
        val validationError = validatePortionInvariants(updatedMeal)
        if (validationError != null) return@runInDomainTransaction validationError

        // Update the parent row in place. Deleting/reinserting it would cascade-delete
        // meal-change requests that refer to this meal.
        mealDao.updateMeal(updatedMeal.toEntity())
        mealDao.deleteMealIngredients(oldMealId)
        mealDao.insertMealIngredients(newIngredients.map {
            it.copy(id = UUID.randomUUID().toString(), mealId = oldMealId).toEntity()
        })
        moveParts(existing.meal.toDomainModel(), updatedMeal)
        notifyMealPlanChangedIfMain(updatedMeal.date)
        DomainResult.Success(updatedMeal)
    }

    override suspend fun availableStock(ingredient: MealIngredient): Double? {
        val usable = listOf(ItemStatus.AVAILABLE, ItemStatus.LOW, ItemStatus.USE_SOON)
        val byId = ingredient.canonicalIngredientId?.let { inventoryDao.getUsableItemsByCanonicalIngredientId(it) }.orEmpty()
        val lots = byId.ifEmpty {
            inventoryDao.getAllItemsSync().filter { lot ->
                lot.status in usable && (
                    com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matches(lot.displayName, ingredient.displayName) ||
                        (lot.category == com.example.chatgpt_mealplanner.core.model.FoodCategory.KITS_MIXES &&
                            com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matchesKit(lot.displayName, ingredient.displayName))
                    )
            }
        }
        if (lots.isEmpty()) return null
        var total = 0.0
        for (lot in lots) {
            if (lot.quantityConfidence == QuantityConfidence.UNKNOWN || lot.quantity == null) return null
            val converted = UnitConverter.convert(lot.quantity, lot.quantityUnit ?: ingredient.plannedUnit, ingredient.plannedUnit, lot.packSize, lot.packSizeUnit)
            total += (converted as? DomainResult.Success)?.value ?: return null
        }
        return total
    }

    override suspend fun stockNotCompared(
        mealId: String,
        overrides: List<ActualIngredientOverride>,
        substitutions: List<IngredientSubstitution>
    ): List<String> {
        val meal = mealDao.getMealWithIngredients(mealId) ?: return emptyList()
        if (LeftoverMeals.sourceMealId(meal.meal.notes) != null) return emptyList()
        val usable = listOf(ItemStatus.AVAILABLE, ItemStatus.LOW, ItemStatus.USE_SOON)
        val usedUpKits = mutableListOf<String>()
        val unchanged = meal.ingredients.map { it.toDomainModel() }.mapNotNull { ingredient ->
            val override = overrides.find { it.mealIngredientId == ingredient.id }
            val quantity = override?.actualQuantity ?: ingredient.actualQuantity
                ?: if (ingredient.optional) 0.0 else ingredient.plannedQuantity
            val unit = override?.actualUnit ?: ingredient.actualUnit ?: ingredient.plannedUnit
            if (quantity <= 0.0) return@mapNotNull null
            val pickedLot = substitutions.find { it.mealIngredientId == ingredient.id }?.selectedInventoryItemId
                ?.let { inventoryDao.getItemById(it) }?.takeIf { it.status in usable }
            val byId = pickedLot?.let { listOf(it) }
                ?: ingredient.canonicalIngredientId?.let { inventoryDao.getUsableItemsByCanonicalIngredientId(it) }.orEmpty()
            val lots = byId.ifEmpty {
                inventoryDao.getAllItemsSync().filter { lot ->
                    lot.status in usable && (
                        com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matches(lot.displayName, ingredient.displayName) ||
                            (lot.category == com.example.chatgpt_mealplanner.core.model.FoodCategory.KITS_MIXES &&
                                com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matchesKit(lot.displayName, ingredient.displayName))
                        )
                }
            }
            var total = 0.0
            val uncompared = mutableListOf<InventoryItemEntity>()
            for (lot in lots.filter { it.quantityConfidence != QuantityConfidence.UNKNOWN }) {
                val converted = UnitConverter.convert(lot.quantity ?: 0.0, lot.quantityUnit ?: unit, unit, lot.packSize, lot.packSizeUnit)
                if (converted is DomainResult.Success) total += converted.value else uncompared += lot
            }
            if (total >= quantity) return@mapNotNull null
            lots.firstOrNull { it.status in usable && isUnrecordedKit(it) }?.let {
                usedUpKits += it.displayName
                return@mapNotNull null
            }
            uncompared.firstOrNull()?.let { lot ->
                "${lot.displayName} (pantry in ${lot.quantityUnit?.name?.lowercase()}, recipe in ${unit.name.lowercase()})"
            } ?: lots.firstOrNull { it.quantityConfidence == QuantityConfidence.UNKNOWN }
                ?.let { "${it.displayName} (amount in pantry not recorded)" }
        }
        val own = usedUpKits.distinct().map { "Marked $it as used up; if you have another, set its amount in your pantry." } +
            if (unchanged.isEmpty()) emptyList() else listOf("Not changed, so update by hand: ${unchanged.joinToString("; ")}.")
        return own + plannedParts(mealId).flatMap { stockNotCompared(it.id) }
    }

    private fun isUnrecordedKit(lot: InventoryItemEntity) =
        lot.category == com.example.chatgpt_mealplanner.core.model.FoodCategory.KITS_MIXES &&
            lot.quantityConfidence == QuantityConfidence.UNKNOWN

    override suspend fun leftoverDaysFor(sourceMealId: String): List<Meal> =
        mealDao.getAllMealsWithIngredientsSync().map { it.meal.toDomainModel() }.filter {
            it.status == MealStatus.PLANNED && LeftoverMeals.sourceMealId(it.notes) == sourceMealId
        }

    override suspend fun changeMealSlot(mealId: String, mealType: com.example.chatgpt_mealplanner.core.model.MealType): DomainResult<Unit> {
        val existing = mealDao.getMealWithIngredients(mealId) ?: return DomainResult.Failure(DomainError.ItemNotFound(mealId))
        if (existing.meal.status != MealStatus.PLANNED) {
            return DomainResult.Failure(DomainError.TransactionFailed("Only planned meals can be moved."))
        }
        val moved = existing.meal.copy(mealType = mealType, updatedAt = System.currentTimeMillis())
        mealDao.insertMeal(moved)
        moveParts(existing.meal.toDomainModel(), moved.toDomainModel())
        notifyMealPlanChangedIfMain(existing.meal.date)
        return DomainResult.Success(Unit)
    }

    override suspend fun deletePlannedMeal(mealId: String): DomainResult<Unit> =
        transactionRunner.runInDomainTransaction {
            val existing = mealDao.getMealWithIngredients(mealId)
                ?: return@runInDomainTransaction DomainResult.Failure(DomainError.ItemNotFound(mealId))

            if (existing.meal.status != MealStatus.PLANNED) {
                return@runInDomainTransaction DomainResult.Failure(
                    DomainError.TransactionFailed("Cannot delete meal with status ${existing.meal.status}. Only PLANNED meals can be deleted.")
                )
            }

            val appRole = appRoleResolver?.getAppRoleAsync()
            val linkedRequests = if (appRole == AppRole.MAIN) {
                val requestDao = mealChangeRequestDao
                    ?: return@runInDomainTransaction DomainResult.Failure(
                        DomainError.TransactionFailed("Meal request sync is unavailable; the meal was not deleted.")
                    )
                requestDao.getRequestsForMealSync(mealId)
            } else {
                emptyList()
            }

            if (linkedRequests.isNotEmpty()) {
                val syncDao = canonicalSyncDao
                    ?: return@runInDomainTransaction DomainResult.Failure(
                        DomainError.TransactionFailed("Canonical sync is unavailable; the meal was not deleted.")
                    )
                val identityManager = householdIdentityManager
                    ?: return@runInDomainTransaction DomainResult.Failure(
                        DomainError.TransactionFailed("Household identity is unavailable; the meal was not deleted.")
                    )
                val mainDeviceId = identityManager.getOrCreateHouseholdIdentity().mainDeviceId
                if (mainDeviceId.isBlank()) {
                    return@runInDomainTransaction DomainResult.Failure(
                        DomainError.TransactionFailed("Main device identity is invalid; the meal was not deleted.")
                    )
                }

                val now = System.currentTimeMillis()
                linkedRequests.forEach { request ->
                    val sequence = syncDao.getSequenceEntity()
                        ?: CanonicalSyncSequenceEntity(singletonId = 1, nextSequence = 1L)
                    val next = sequence.nextSequence
                    syncDao.updateSequenceEntity(sequence.copy(nextSequence = next + 1L))
                    syncDao.insertCanonicalOperation(
                        CanonicalSyncOperationEntity(
                            operationId = UUID.randomUUID().toString(),
                            deviceId = mainDeviceId,
                            deviceSequence = next,
                            protocolVersion = SYNC_PROTOCOL_VERSION,
                            operationType = SyncOperationType.UPDATE_MEAL_CHANGE_REQUEST_STATUS.name,
                            payloadJson = json.encodeToString(
                                UpdateMealChangeRequestStatusPayloadDto(
                                    requestId = request.id,
                                    status = "DELETED",
                                    mainResponse = null
                                )
                            ),
                            createdAt = now,
                            canonicalSequence = next,
                            receivedAt = now,
                            status = SyncOperationStatus.APPLIED.name,
                            resultCode = "SUCCESS"
                        )
                    )
                }
            }

            // Uncooked parts go with their meal; cooked ones stay as history.
            plannedParts(mealId).forEach { part ->
                val removed = deletePlannedMeal(part.id)
                if (removed is DomainResult.Failure) return@runInDomainTransaction removed
            }

            // The feed events and FK-cascading meal deletion share this Room transaction.
            // A Follower can replay each exact request ID later, including after being offline.
            mealDao.deleteMeal(mealId)
            notifyMealPlanChangedIfMain(existing.meal.date)
            DomainResult.Success(Unit)
        }

    override suspend fun markMealSkipped(mealId: String): DomainResult<Unit> {
        val existing = mealDao.getMealWithIngredients(mealId)
            ?: return DomainResult.Failure(DomainError.ItemNotFound(mealId))

        if (existing.meal.status == MealStatus.COOKED) {
            return DomainResult.Failure(
                DomainError.TransactionFailed("Cooked meals cannot be skipped")
            )
        }

        val updatedMeal = existing.meal.toDomainModel().copy(
            status = MealStatus.SKIPPED,
            updatedAt = System.currentTimeMillis()
        )
        mealDao.insertMeal(updatedMeal.toEntity())
        plannedParts(mealId).forEach { markMealSkipped(it.id) }
        return DomainResult.Success(Unit)
    }

    override suspend fun markMealCancelled(mealId: String): DomainResult<Unit> {
        val existing = mealDao.getMealWithIngredients(mealId)
            ?: return DomainResult.Failure(DomainError.ItemNotFound(mealId))

        if (existing.meal.status == MealStatus.COOKED) {
            return DomainResult.Failure(
                DomainError.TransactionFailed("Cooked meals cannot be cancelled")
            )
        }

        val updatedMeal = existing.meal.toDomainModel().copy(
            status = MealStatus.CANCELLED,
            updatedAt = System.currentTimeMillis()
        )
        mealDao.insertMeal(updatedMeal.toEntity())
        plannedParts(mealId).forEach { markMealCancelled(it.id) }
        return DomainResult.Success(Unit)
    }

    override suspend fun restoreMealToPlanned(mealId: String): DomainResult<Unit> {
        val existing = mealDao.getMealWithIngredients(mealId)
            ?: return DomainResult.Failure(DomainError.ItemNotFound(mealId))

        if (existing.meal.status == MealStatus.COOKED) {
            return DomainResult.Failure(
                DomainError.TransactionFailed("Cooked meals cannot be modified")
            )
        }

        val updatedMeal = existing.meal.toDomainModel().copy(
            status = MealStatus.PLANNED,
            updatedAt = System.currentTimeMillis()
        )
        mealDao.insertMeal(updatedMeal.toEntity())
        partsOf(mealId).filter { it.status == MealStatus.SKIPPED || it.status == MealStatus.CANCELLED }
            .forEach { restoreMealToPlanned(it.id) }
        return DomainResult.Success(Unit)
    }

    override suspend fun markMealCooked(
        mealId: String,
        actualIngredientOverrides: List<ActualIngredientOverride>,
        substitutions: List<IngredientSubstitution>,
        leftoverStorageLocation: StorageLocation
    ): DomainResult<Unit> {
        // A planned "Leftovers: X" day uses up portions already in the pantry; nothing is cooked or deducted.
        val planned = mealDao.getMealWithIngredients(mealId)?.meal?.toDomainModel()
        val leftoverSource = planned?.let { LeftoverMeals.sourceMealId(it.notes) }
        if (planned != null && leftoverSource != null) {
            if (planned.status == MealStatus.COOKED) {
                return DomainResult.Failure(DomainError.DuplicateOperation("Meal $mealId is already marked as COOKED"))
            }
            val now = System.currentTimeMillis()
            mealDao.insertMeal(planned.copy(status = MealStatus.COOKED, cookedAt = now, updatedAt = now).toEntity())
            takePantryPortions(leftoverSource, planned.servings)
            return DomainResult.Success(Unit)
        }
        // Serving the meal means its parts were made, including any not ticked off on their own.
        if (planned?.status == MealStatus.PLANNED) {
            plannedParts(mealId).forEach { part ->
                if (markMealCooked(part.id, emptyList(), emptyList(), leftoverStorageLocation) is DomainResult.Failure) {
                    return DomainResult.Failure(
                        DomainError.TransactionFailed("${part.title} couldn't be marked cooked. Open that part and cook it first.")
                    )
                }
            }
        }
        val result = markMealCookedInTransaction(mealId, actualIngredientOverrides, substitutions, leftoverStorageLocation)
        if (result is DomainResult.Success && planned != null) addPantryPortions(planned, leftoverStorageLocation)
        return result
    }

    /** Everything a batch makes beyond what the household eats at the meal goes in the pantry as portions. */
    private suspend fun addPantryPortions(meal: Meal, storage: StorageLocation) {
        val extras = (meal.batchPortions - meal.servings).coerceAtLeast(0)
        val inventory = inventoryDomainService ?: return
        if (extras == 0) return
        inventory.addItem(
            InventoryItem(
                canonicalName = "leftover ${meal.title}".lowercase(),
                displayName = "Leftover ${meal.title}",
                category = FoodCategory.READY_MEALS,
                storageLocation = storage,
                quantity = extras.toDouble(),
                quantityUnit = QuantityUnit.PORTION,
                quantityConfidence = QuantityConfidence.EXACT,
                // Cooked food keeps 2 days chilled (1 for rice); the app flags it to be used first. Frozen portions keep.
                status = if (storage == StorageLocation.FREEZER) ItemStatus.AVAILABLE else ItemStatus.USE_SOON,
                frozen = storage == StorageLocation.FREEZER,
                purchaseDate = meal.date,
                useByDate = if (storage == StorageLocation.FREEZER) null else runCatching {
                    java.time.LocalDate.parse(meal.date).plusDays(if (meal.title.contains("rice", ignoreCase = true)) 1L else 2L).toString()
                }.getOrNull(),
                notes = LeftoverMeals.noteFor(meal.id)
            )
        )
    }

    /** Eating portions of a batch (a planned leftovers day, or the Leftovers tab) takes them out of the pantry too. */
    override suspend fun takePantryPortions(sourceMealId: String, portions: Int) {
        val inventory = inventoryDomainService ?: return
        val item = inventoryDao.getAllItemsSync().firstOrNull {
            LeftoverMeals.sourceMealId(it.notes) == sourceMealId && it.status != ItemStatus.OUT && it.status != ItemStatus.DISCARDED
        } ?: return
        val remaining = ((item.quantity ?: 0.0) - portions).coerceAtLeast(0.0)
        if (remaining <= 0.0) inventory.markAsOut(item.id)
        else inventory.recordUserCorrection(item.id, remaining, QuantityUnit.PORTION, QuantityConfidence.EXACT)
    }

    private suspend fun markMealCookedInTransaction(
        mealId: String,
        actualIngredientOverrides: List<ActualIngredientOverride>,
        substitutions: List<IngredientSubstitution>,
        leftoverStorageLocation: StorageLocation
    ): DomainResult<Unit> {
        // Phase A: Pre-validation & Resolution (READ-ONLY)
        val mealWithIngs = mealDao.getMealWithIngredients(mealId)
            ?: return DomainResult.Failure(DomainError.ItemNotFound(mealId))

        val meal = mealWithIngs.meal.toDomainModel()
        if (meal.status == MealStatus.COOKED) {
            return DomainResult.Failure(
                DomainError.DuplicateOperation("Meal $mealId is already marked as COOKED")
            )
        }
        if (meal.status == MealStatus.CANCELLED || meal.status == MealStatus.SKIPPED) {
            return DomainResult.Failure(
                DomainError.TransactionFailed("Cannot cook a ${meal.status} meal directly. Restore to PLANNED first.")
            )
        }

        if (transactionDao.hasCookedTransactionForMeal(mealId)) {
            return DomainResult.Failure(
                DomainError.DuplicateOperation("Cooked inventory transaction already exists for meal $mealId")
            )
        }

        val portionError = validatePortionInvariants(meal)
        if (portionError != null) return portionError

        // Validate substitution target XOR rule
        for (sub in substitutions) {
            if (!sub.isValid()) {
                return DomainResult.Failure(
                    DomainError.TransactionFailed("Invalid substitution for ingredient ${sub.mealIngredientId}: exactly one target must be specified")
                )
            }
        }

        val ingredients = mealWithIngs.ingredients.map { it.toDomainModel() }

        data class DeductionRequirement(
            val ingredient: MealIngredient,
            val effectiveQty: Double,
            val effectiveUnit: QuantityUnit,
            val selectedLotId: String?,
            val selectedCanonicalId: String?,
            val updatedIngredientModel: MealIngredient
        )

        val requirements = mutableListOf<DeductionRequirement>()

        for (ing in ingredients) {
            val override = actualIngredientOverrides.find { it.mealIngredientId == ing.id }
            val sub = substitutions.find { it.mealIngredientId == ing.id }

            val actualQty = override?.actualQuantity ?: sub?.actualQuantity ?: ing.actualQuantity
            val actualUnit = override?.actualUnit ?: sub?.actualUnit ?: ing.actualUnit ?: ing.plannedUnit

            if (actualQty != null && actualQty < 0.0) {
                return DomainResult.Failure(DomainError.InvalidQuantity(actualQty))
            }

            // Check optional ingredient omission
            if (ing.optional && (actualQty == null || actualQty == 0.0) && sub == null) {
                requirements.add(
                    DeductionRequirement(
                        ingredient = ing,
                        effectiveQty = 0.0,
                        effectiveUnit = actualUnit,
                        selectedLotId = null,
                        selectedCanonicalId = null,
                        updatedIngredientModel = ing.copy(actualQuantity = 0.0, actualUnit = actualUnit)
                    )
                )
                continue
            }

            // Non-optional required ingredient with actual quantity = 0
            if ((actualQty == 0.0) && sub == null) {
                requirements.add(
                    DeductionRequirement(
                        ingredient = ing,
                        effectiveQty = 0.0,
                        effectiveUnit = actualUnit,
                        selectedLotId = null,
                        selectedCanonicalId = null,
                        updatedIngredientModel = ing.copy(actualQuantity = 0.0, actualUnit = actualUnit)
                    )
                )
                continue
            }

            val requiredQty = actualQty ?: ing.plannedQuantity
            val targetLotId = sub?.selectedInventoryItemId
            val targetCanonicalId = sub?.selectedCanonicalIngredientId ?: ing.canonicalIngredientId

            val updatedModel = ing.copy(
                actualQuantity = requiredQty,
                actualUnit = actualUnit,
                substitutedCanonicalIngredientId = sub?.selectedCanonicalIngredientId,
                substitutedDisplayName = if (sub != null) "Substituted Ingredient" else null
            )

            requirements.add(
                DeductionRequirement(
                    ingredient = ing,
                    effectiveQty = requiredQty,
                    effectiveUnit = actualUnit,
                    selectedLotId = targetLotId,
                    selectedCanonicalId = targetCanonicalId,
                    updatedIngredientModel = updatedModel
                )
            )
        }

        // Validate stock availability for non-zero requirements
        data class PlanDeductionStep(
            val requirement: DeductionRequirement,
            val candidateLots: List<InventoryItemEntity>
        )

        val planSteps = mutableListOf<PlanDeductionStep>()

        suspend fun usableLotsByName(name: String): List<InventoryItemEntity> =
            inventoryDao.getAllItemsSync().filter { lot ->
                lot.status in listOf(ItemStatus.AVAILABLE, ItemStatus.LOW, ItemStatus.USE_SOON) &&
                    (com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matches(lot.displayName, name) ||
                        (lot.category == com.example.chatgpt_mealplanner.core.model.FoodCategory.KITS_MIXES &&
                            com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matchesKit(lot.displayName, name)))
            }

        for (req in requirements) {
            if (req.effectiveQty <= 0.0) continue

            val candidateLots = when {
                req.selectedLotId != null -> {
                    val lot = inventoryDao.getItemById(req.selectedLotId)
                    if (lot != null && lot.status in listOf(ItemStatus.AVAILABLE, ItemStatus.LOW, ItemStatus.USE_SOON)) {
                        listOf(lot)
                    } else emptyList()
                }
                // Ingredients Claude names usually have no canonical ID, and pantry items added by hand or from a receipt may have
                // none either, so fall back to the same name matching the shopping list uses ("diced chicken breast" is stock for
                // "boneless skinless chicken breast, diced").
                req.selectedCanonicalId != null ->
                    inventoryDao.getUsableItemsByCanonicalIngredientId(req.selectedCanonicalId)
                        .ifEmpty { usableLotsByName(req.ingredient.displayName) }
                else -> usableLotsByName(req.ingredient.displayName)
            }

            // Order lots FIFO: opened first, then useByDate ASC, bestBeforeDate ASC, purchaseDate ASC, createdAt ASC
            val sortedLots = candidateLots.sortedWith(
                compareByDescending<InventoryItemEntity> { it.opened == true }
                    .thenBy(nullsLast()) { it.useByDate }
                    .thenBy(nullsLast()) { it.bestBeforeDate }
                    .thenBy(nullsLast()) { it.purchaseDate }
                    .thenBy { it.createdAt }
            )

            // Aggregate usable quantity
            var usableTotal = 0.0
            var hasUnknownLot = false
            val comparableLots = mutableListOf<InventoryItemEntity>()
            var hasUncomparableLot = false

            for (lot in sortedLots) {
                if (lot.quantityConfidence == QuantityConfidence.UNKNOWN) {
                    hasUnknownLot = true
                    comparableLots += lot
                    continue
                }
                val lotQty = lot.quantity ?: 0.0
                val unitResult = UnitConverter.convert(
                    value = lotQty,
                    from = lot.quantityUnit ?: req.effectiveUnit,
                    to = req.effectiveUnit,
                    packSize = lot.packSize,
                    packSizeUnit = lot.packSizeUnit
                )
                when (unitResult) {
                    is DomainResult.Success -> {
                        usableTotal += unitResult.value
                        comparableLots += lot
                    }
                    // Grams in the pantry against a recipe that counts, say: there is no honest sum, so leave that stock alone.
                    is DomainResult.Failure -> hasUncomparableLot = true
                }
            }

            // Stock that can't be compared, or whose amount nobody recorded, may well cover the rest, so neither stops
            // the meal being marked cooked. [stockNotCompared] tells the user which amounts to update.
            if (usableTotal < req.effectiveQty && !hasUncomparableLot && !hasUnknownLot) {
                return DomainResult.Failure(
                    DomainError.InsufficientQuantity(
                        available = usableTotal,
                        requested = req.effectiveQty,
                        unit = req.effectiveUnit,
                        displayName = req.ingredient.displayName
                    )
                )
            }

            planSteps.add(PlanDeductionStep(req, comparableLots))
        }

        // Phase B: Execution (MUTATION inside guaranteed atomic rollback transaction)
        val appRole = appRoleResolver?.getAppRoleAsync()
        if (appRole == AppRole.FOLLOWER) {
            return DomainResult.Failure(DomainError.TransactionFailed("Follower meal deduction not supported directly on Main storage"))
        }

        val syncDao = canonicalSyncDao
        val identityMgr = householdIdentityManager
        val mainDeviceId = identityMgr?.getOrCreateHouseholdIdentity()?.mainDeviceId.orEmpty()

        if (appRole == AppRole.MAIN) {
            if (syncDao == null) {
                return DomainResult.Failure(DomainError.TransactionFailed("CanonicalSyncDao unavailable on Main"))
            }
            if (identityMgr == null || mainDeviceId.isBlank()) {
                return DomainResult.Failure(DomainError.TransactionFailed("Household identity dependencies unavailable on Main"))
            }
        }

        return transactionRunner.runInDomainTransaction {
            val now = System.currentTimeMillis()

            suspend fun publishSetQuantity(oldLot: InventoryItemEntity, newQty: Double) {
                if (newQty.isNaN() || newQty.isInfinite() || newQty < 0.0) {
                    throw TransactionAbortException(DomainError.InvalidQuantity(newQty))
                }

                if (syncDao != null && mainDeviceId.isNotBlank()) {
                    val seqEntity = syncDao.getSequenceEntity() ?: CanonicalSyncSequenceEntity(singletonId = 1, nextSequence = 1L)
                    val allocatedSequence = seqEntity.nextSequence
                    syncDao.updateSequenceEntity(seqEntity.copy(nextSequence = allocatedSequence + 1L))

                    val setQtyPayload = SetQuantityPayloadDto(absoluteQuantity = newQty)
                    val payloadJson = json.encodeToString(setQtyPayload)

                    val canonicalOp = CanonicalSyncOperationEntity(
                        operationId = UUID.randomUUID().toString(),
                        deviceId = mainDeviceId,
                        deviceSequence = allocatedSequence,
                        protocolVersion = SYNC_PROTOCOL_VERSION,
                        operationType = SyncOperationType.SET_QUANTITY.name,
                        targetItemId = oldLot.id,
                        baseRevision = oldLot.revision,
                        payloadJson = payloadJson,
                        createdAt = now,
                        canonicalSequence = allocatedSequence,
                        receivedAt = now,
                        status = SyncOperationStatus.APPLIED.name,
                        resultCode = "APPLIED",
                        resultPayloadJson = null
                    )
                    syncDao.insertCanonicalOperation(canonicalOp)
                }
            }

            for (step in planSteps) {
                var remainingToDeduct = step.requirement.effectiveQty

                for (lot in step.candidateLots) {
                    if (remainingToDeduct <= ROUNDING_CRUMB) break
                    if (lot.quantityConfidence == QuantityConfidence.UNKNOWN) continue

                    val lotUnit = lot.quantityUnit ?: step.requirement.effectiveUnit

                    // Calculate requirement in lot's stored unit
                    val reqInLotUnitResult = UnitConverter.convert(
                        value = remainingToDeduct,
                        from = step.requirement.effectiveUnit,
                        to = lotUnit,
                        packSize = lot.packSize,
                        packSizeUnit = lot.packSizeUnit
                    )
                    val reqInLotUnit = when (reqInLotUnitResult) {
                        is DomainResult.Success -> reqInLotUnitResult.value
                        is DomainResult.Failure -> return@runInDomainTransaction reqInLotUnitResult
                    }

                    // The multipack sums below need the stock and the pack size in the same unit. Stock counted as whole
                    // packs or items ("2 PACK" of 500 g) is simply reduced, part packs included.
                    val countedWhole = lotUnit in UnitConverter.WHOLE_ITEMS && lot.packSizeUnit != lotUnit

                    if (lot.opened == true || lot.packCount == null || countedWhole) {
                        val lotQty = lot.quantity ?: 0.0
                        val needed = minOf(lotQty, reqInLotUnit)
                        // A scrap left over (a few grams of pesto, 50 g of chicken) is used up with the meal, unless it is a staple.
                        val takeAll = !lot.staple && com.example.chatgpt_mealplanner.core.util.StockRemainder.isSmallRemainder(lotQty, needed, lot.quantityUnit)
                        val actualDeductInLotUnit = if (takeAll) lotQty else needed
                        // Part-pack sums can leave a rounding crumb such as 0.0000000001 of a pack.
                        // Packs are shown to three places, so three thirds leave 0.001 of a pack: that is used up too.
                        val crumb = if (lotUnit in UnitConverter.WHOLE_ITEMS) PART_PACK_CRUMB else ROUNDING_CRUMB
                        val newQty = (lotQty - actualDeductInLotUnit).let { if (it < crumb) 0.0 else it }
                        val newStatus = if (newQty <= 0.0) ItemStatus.OUT else lot.status

                        val updatedLot = lot.copy(
                            quantity = newQty,
                            packCount = if (countedWhole) null else lot.packCount,
                            status = newStatus,
                            updatedAt = now,
                            revision = lot.revision + 1L
                        )
                        inventoryDao.updateItem(updatedLot)
                        publishSetQuantity(lot, newQty)

                        val tx = InventoryTransactionEntity(
                            id = UUID.randomUUID().toString(),
                            inventoryItemId = lot.id,
                            type = TransactionType.COOKED,
                            quantityChange = -actualDeductInLotUnit,
                            unit = lotUnit,
                            mealId = mealId,
                            note = "Deducted for cooked meal: ${meal.title}",
                            timestamp = now
                        )
                        transactionDao.insertTransaction(tx)

                        val deductedInReqUnitResult = UnitConverter.convert(
                            value = actualDeductInLotUnit,
                            from = lotUnit,
                            to = step.requirement.effectiveUnit,
                            packSize = lot.packSize,
                            packSizeUnit = lot.packSizeUnit
                        )
                        val deductedInReqUnit = when (deductedInReqUnitResult) {
                            is DomainResult.Success -> deductedInReqUnitResult.value
                            is DomainResult.Failure -> return@runInDomainTransaction deductedInReqUnitResult
                        }
                        remainingToDeduct -= deductedInReqUnit

                    } else if (lot.packCount > 0) {
                        val packSize = lot.packSize ?: lot.quantity ?: 0.0
                        val totalUnopenedQty = lot.packCount * packSize

                        if (reqInLotUnit >= totalUnopenedQty) {
                            // Case: Consume whole unopened multipack completely
                            val updatedLot = lot.copy(
                                packCount = 0,
                                quantity = 0.0,
                                status = ItemStatus.OUT,
                                updatedAt = now,
                                revision = lot.revision + 1L
                            )
                            inventoryDao.updateItem(updatedLot)
                            publishSetQuantity(lot, 0.0)

                            val tx = InventoryTransactionEntity(
                                id = UUID.randomUUID().toString(),
                                inventoryItemId = lot.id,
                                type = TransactionType.COOKED,
                                quantityChange = -totalUnopenedQty,
                                unit = lotUnit,
                                mealId = mealId,
                                note = "Deducted full multipack for cooked meal: ${meal.title}",
                                timestamp = now
                            )
                            transactionDao.insertTransaction(tx)

                            remainingToDeduct -= convertValue(totalUnopenedQty, lotUnit, step.requirement.effectiveUnit, packSize, lot.packSizeUnit)
                        } else {
                            // Check exact inner unit deduction vs split
                            val fullPacksToDeduct = (reqInLotUnit / packSize).toInt()
                            val remainderInLotUnit = reqInLotUnit - (fullPacksToDeduct * packSize)

                            var currentPackCount = lot.packCount - fullPacksToDeduct
                            var consumedQty = fullPacksToDeduct * packSize

                            if (remainderInLotUnit == 0.0) {
                                // Case A: Consumes exact whole inner units (e.g. 405g from 2x405g -> packCount 1, no residual opened lot)
                                val newUnopenedQty = currentPackCount * packSize
                                val updatedLot = lot.copy(
                                    packCount = currentPackCount,
                                    quantity = newUnopenedQty,
                                    status = if (currentPackCount <= 0) ItemStatus.OUT else lot.status,
                                    updatedAt = now,
                                    revision = lot.revision + 1L
                                )
                                inventoryDao.updateItem(updatedLot)
                                publishSetQuantity(lot, newUnopenedQty)

                                val tx = InventoryTransactionEntity(
                                    id = UUID.randomUUID().toString(),
                                    inventoryItemId = lot.id,
                                    type = TransactionType.COOKED,
                                    quantityChange = -reqInLotUnit,
                                    unit = lotUnit,
                                    mealId = mealId,
                                    note = "Deducted exact pack unit(s) for cooked meal: ${meal.title}",
                                    timestamp = now
                                )
                                transactionDao.insertTransaction(tx)
                                remainingToDeduct = 0.0
                            } else {
                                // Case B / C: Consumes partial inner unit -> split 1 pack into opened residual lot
                                currentPackCount -= 1
                                consumedQty += remainderInLotUnit

                                val newUnopenedQty = currentPackCount * packSize
                                val updatedLot = lot.copy(
                                    packCount = currentPackCount,
                                    quantity = newUnopenedQty,
                                    status = if (currentPackCount <= 0) ItemStatus.OUT else lot.status,
                                    updatedAt = now,
                                    revision = lot.revision + 1L
                                )
                                inventoryDao.updateItem(updatedLot)
                                publishSetQuantity(lot, newUnopenedQty)

                                val tx = InventoryTransactionEntity(
                                    id = UUID.randomUUID().toString(),
                                    inventoryItemId = lot.id,
                                    type = TransactionType.COOKED,
                                    quantityChange = -consumedQty,
                                    unit = lotUnit,
                                    mealId = mealId,
                                    note = "Deducted from multipack for cooked meal: ${meal.title}",
                                    timestamp = now
                                )
                                transactionDao.insertTransaction(tx)

                                // Create opened residual lot
                                val openedResidualQty = packSize - remainderInLotUnit
                                val residualIsScrap = !lot.staple &&
                                    com.example.chatgpt_mealplanner.core.util.StockRemainder.isSmallRemainder(packSize, remainderInLotUnit, lot.packSizeUnit ?: lot.quantityUnit)
                                if (openedResidualQty > 0.0 && !residualIsScrap) {
                                    val residualLot = InventoryItemEntity(
                                        id = UUID.randomUUID().toString(),
                                        barcode = lot.barcode,
                                        canonicalIngredientId = lot.canonicalIngredientId,
                                        canonicalName = lot.canonicalName,
                                        displayName = lot.displayName,
                                        brand = lot.brand,
                                        category = lot.category,
                                        storageLocation = lot.storageLocation,
                                        quantity = openedResidualQty,
                                        quantityUnit = lot.quantityUnit,
                                        packCount = null,
                                        packSize = lot.packSize,
                                        packSizeUnit = lot.packSizeUnit,
                                        quantityConfidence = lot.quantityConfidence,
                                        status = ItemStatus.AVAILABLE,
                                        opened = true,
                                        frozen = lot.frozen,
                                        staple = lot.staple,
                                        purchaseDate = lot.purchaseDate,
                                        openedDate = java.time.LocalDate.now().toString(),
                                        useByDate = lot.useByDate,
                                        bestBeforeDate = lot.bestBeforeDate,
                                        notes = lot.notes,
                                        createdAt = now,
                                        updatedAt = now
                                    )
                                    inventoryDao.insertItem(residualLot)
                                }
                                remainingToDeduct = 0.0
                            }
                        }
                    }
                }

                // A kit is used in one go, so one with no recorded amount is used up by the meal that draws on it. Left
                // in stock, the shopping list would think the household still had it.
                if (remainingToDeduct > ROUNDING_CRUMB) {
                    step.candidateLots.firstOrNull { isUnrecordedKit(it) }?.let { kit ->
                        inventoryDao.updateItem(
                            kit.copy(quantity = 0.0, packCount = null, status = ItemStatus.OUT, updatedAt = now, revision = kit.revision + 1L)
                        )
                        publishSetQuantity(kit, 0.0)
                        transactionDao.insertTransaction(
                            InventoryTransactionEntity(
                                id = UUID.randomUUID().toString(),
                                inventoryItemId = kit.id,
                                type = TransactionType.COOKED,
                                quantityChange = -(kit.quantity ?: 0.0),
                                unit = kit.quantityUnit ?: step.requirement.effectiveUnit,
                                mealId = mealId,
                                note = "Used up kit for cooked meal: ${meal.title}",
                                timestamp = now
                            )
                        )
                    }
                }
            }

            // Leftover Creation
            if (meal.leftoverPortions > 0) {
                val leftover = LeftoverEntity(
                    id = UUID.randomUUID().toString(),
                    sourceMealId = mealId,
                    name = meal.title,
                    initialPortions = meal.leftoverPortions,
                    portions = meal.leftoverPortions,
                    storageLocation = leftoverStorageLocation,
                    status = LeftoverStatus.AVAILABLE,
                    createdDate = meal.date,
                    consumeByDate = null,
                    createdAt = now,
                    updatedAt = now
                )
                leftoverDao.insertLeftover(leftover)
            }

            // Update Meal Status & Meal Ingredients Actuals
            val updatedMeal = meal.copy(
                status = MealStatus.COOKED,
                cookedAt = now,
                updatedAt = now
            )
            mealDao.insertMeal(updatedMeal.toEntity())

            val updatedIngredients = requirements.map { it.updatedIngredientModel }
            mealDao.insertMealIngredients(updatedIngredients.map { it.toEntity() })

            DomainResult.Success(Unit)
        }
    }

    override suspend fun consumeLeftoverPortions(
        leftoverId: String,
        portionsToConsume: Int
    ): DomainResult<Unit> {
        val entity = leftoverDao.getLeftoverById(leftoverId)
            ?: return DomainResult.Failure(DomainError.ItemNotFound(leftoverId))

        if (entity.status != LeftoverStatus.AVAILABLE) {
            return DomainResult.Failure(DomainError.TransactionFailed("Leftover is not available"))
        }

        val newPortions = (entity.portions - portionsToConsume).coerceAtLeast(0)
        val newStatus = if (newPortions == 0) LeftoverStatus.CONSUMED else entity.status

        val updated = entity.copy(
            portions = newPortions,
            status = newStatus,
            updatedAt = System.currentTimeMillis()
        )
        leftoverDao.insertLeftover(updated)
        entity.sourceMealId?.let { takePantryPortions(it, entity.portions - newPortions) }
        return DomainResult.Success(Unit)
    }

    override suspend fun setLeftoverPortions(leftoverId: String, portions: Int): DomainResult<Unit> {
        val entity = leftoverDao.getLeftoverById(leftoverId)
            ?: return DomainResult.Failure(DomainError.ItemNotFound(leftoverId))
        if (entity.status != LeftoverStatus.AVAILABLE) {
            return DomainResult.Failure(DomainError.TransactionFailed("Leftover is not available"))
        }
        if (portions < 0) return DomainResult.Failure(DomainError.InvalidQuantity(portions.toDouble()))
        val delta = portions - entity.portions
        when {
            delta < 0 -> return consumeLeftoverPortions(leftoverId, -delta)
            delta == 0 -> return DomainResult.Success(Unit)
        }
        leftoverDao.insertLeftover(
            entity.copy(
                portions = portions,
                initialPortions = maxOf(entity.initialPortions, portions),
                updatedAt = System.currentTimeMillis()
            )
        )
        entity.sourceMealId?.let { sourceId ->
            val inventory = inventoryDomainService ?: return@let
            val item = inventoryDao.getAllItemsSync().firstOrNull {
                LeftoverMeals.sourceMealId(it.notes) == sourceId && it.status != ItemStatus.OUT && it.status != ItemStatus.DISCARDED
            }
            if (item != null) {
                inventory.recordUserCorrection(item.id, (item.quantity ?: 0.0) + delta, QuantityUnit.PORTION, QuantityConfidence.EXACT)
            }
        }
        return DomainResult.Success(Unit)
    }

    override suspend fun discardLeftover(leftoverId: String): DomainResult<Unit> {
        val entity = leftoverDao.getLeftoverById(leftoverId)
            ?: return DomainResult.Failure(DomainError.ItemNotFound(leftoverId))

        val updated = entity.copy(
            portions = 0,
            status = LeftoverStatus.DISCARDED,
            updatedAt = System.currentTimeMillis()
        )
        leftoverDao.insertLeftover(updated)
        entity.sourceMealId?.let { takePantryPortions(it, entity.portions) }
        return DomainResult.Success(Unit)
    }

    private val ROUNDING_CRUMB = 1e-9
    private val PART_PACK_CRUMB = 0.01

    private fun validatePortionInvariants(meal: Meal): DomainResult.Failure? {
        if (meal.servings <= 0 || meal.batchPortions <= 0 || meal.immediatePortions < 0 || meal.leftoverPortions < 0) {
            return DomainResult.Failure(
                DomainError.TransactionFailed("Portion counts must be non-negative, with servings and batchPortions > 0")
            )
        }
        if (meal.batchPortions != meal.immediatePortions + meal.leftoverPortions) {
            return DomainResult.Failure(
                DomainError.TransactionFailed("batchPortions (${meal.batchPortions}) must equal immediatePortions (${meal.immediatePortions}) + leftoverPortions (${meal.leftoverPortions})")
            )
        }
        return null
    }

    private fun convertValue(
        value: Double,
        from: QuantityUnit,
        to: QuantityUnit,
        packSize: Double?,
        packSizeUnit: QuantityUnit?
    ): Double {
        return when (val res = UnitConverter.convert(value, from, to, packSize, packSizeUnit)) {
            is DomainResult.Success -> res.value
            is DomainResult.Failure -> value
        }
    }
}
