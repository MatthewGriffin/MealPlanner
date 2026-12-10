package com.example.chatgpt_mealplanner.feature.mealplanner

import com.example.chatgpt_mealplanner.core.util.rethrowIfCancelled
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.chatgpt_mealplanner.core.model.ActualIngredientOverride
import com.example.chatgpt_mealplanner.core.model.DomainError
import com.example.chatgpt_mealplanner.core.model.DomainResult
import com.example.chatgpt_mealplanner.core.model.IngredientSubstitution
import com.example.chatgpt_mealplanner.core.model.Meal
import com.example.chatgpt_mealplanner.core.model.MealIngredient
import com.example.chatgpt_mealplanner.core.model.MealWithIngredients
import com.example.chatgpt_mealplanner.core.model.StorageLocation
import com.example.chatgpt_mealplanner.core.repository.MealChangeRequestRepository
import com.example.chatgpt_mealplanner.core.repository.MealRepository
import com.example.chatgpt_mealplanner.core.service.MealDomainService
import com.example.chatgpt_mealplanner.core.sync.AppRoleResolver
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MealPlannerViewModel @Inject constructor(
    private val mealDomainService: MealDomainService,
    private val mealRepository: MealRepository,
    private val mealChangeRequestRepository: MealChangeRequestRepository,
    private val appRoleResolver: AppRoleResolver,
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context? = null,
    private val followerSyncScheduler: com.example.chatgpt_mealplanner.core.sync.follower.worker.FollowerSyncScheduler? = null,
    private val inventoryRepository: com.example.chatgpt_mealplanner.core.repository.InventoryRepository? = null,
    private val ingredientAliases: com.example.chatgpt_mealplanner.core.util.IngredientAliases? = null
) : ViewModel() {

    private val todayIsoDate: String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

    private val selectedDateFlow = MutableStateFlow(todayIsoDate)
    private val activeTabFlow = MutableStateFlow(MealPlannerTab.PLANNER)
    private val userMessageFlow = MutableStateFlow<String?>(null)
    private val isLoadingFlow = MutableStateFlow(false)
    private val mealToCookFlow = MutableStateFlow<MealWithIngredients?>(null)
    private val mealToAddOrEditFlow = MutableStateFlow<MealWithIngredients?>(null)
    private val showAddDialogFlow = MutableStateFlow(false)

    @Volatile
    private var pollingJob: kotlinx.coroutines.Job? = null

    @Volatile
    private var isPlannerForeground = false

    private var previousRequestStatuses: Map<String, String>? = null

    private var latestPollingRequests =
        emptyList<com.example.chatgpt_mealplanner.core.database.entity.MealChangeRequestEntity>()
    private var latestIsFollower = false

    val isPollingActive: Boolean
        get() = pollingJob?.isActive == true

    private data class SelectedDateMeals(val date: String, val meals: List<MealWithIngredients>)

    private val mealsForSelectedDateFlow = selectedDateFlow.flatMapLatest { date ->
        mealRepository.observeMealsForDate(date)
            .map { meals -> SelectedDateMeals(date, meals) }
            .onEach { result ->
                val ids = result.meals.map { it.meal.id }
                val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
                logDiagnostic("PLANNER_QUERY", "selectedDate=\"$date\" returnedMealIds=$ids")
                logDiagnostic("PLANNER_UI_STATE", "selectedDate=\"$date\" today=\"$today\" visibleMealIds=$ids")
            }
    }

    private val recentCookedRefreshFlow = MutableStateFlow(0)

    private val recentCookedMealsFlow = recentCookedRefreshFlow.flatMapLatest {
        flow { emit(mealRepository.getRecentCookedMeals(14)) }
    }

    private val allChangeRequestsFlow = mealChangeRequestRepository.observeAllRequests()

    @Suppress("UNCHECKED_CAST")
    val uiState: StateFlow<MealPlannerUiState> = combine(
        selectedDateFlow,
        activeTabFlow,
        mealsForSelectedDateFlow,
        recentCookedMealsFlow,
        userMessageFlow,
        isLoadingFlow,
        mealToCookFlow,
        mealToAddOrEditFlow,
        showAddDialogFlow,
        allChangeRequestsFlow,
        mealRepository.observeLinkedMeals().onStart { emit(emptyList()) }
    ) { flows ->
        MealPlannerUiState(
            selectedDate = flows[0] as String,
            activeTab = flows[1] as MealPlannerTab,
            mealsForSelectedDate = (flows[2] as? SelectedDateMeals)?.takeIf { it.date == flows[0] }?.meals.orEmpty(),
            isMealPlanLoading = (flows[2] as? SelectedDateMeals)?.date != flows[0],
            recentCookedMeals = flows[3] as List<MealWithIngredients>,
            userMessage = flows[4] as String?,
            isLoading = flows[5] as Boolean,
            mealToCook = flows[6] as MealWithIngredients?,
            mealToAddOrEdit = flows[7] as MealWithIngredients?,
            showAddDialog = flows[8] as Boolean,
            allChangeRequests = flows[9] as List<com.example.chatgpt_mealplanner.core.database.entity.MealChangeRequestEntity>,
            isFollower = appRoleResolver.isFollower(),
            linkedMeals = flows[10] as List<MealWithIngredients>,
            mealTitleMap = (flows[2] as? SelectedDateMeals)?.takeIf { it.date == flows[0] }?.meals.orEmpty().associate { it.meal.id to it.meal.title }
        )
    }.onEach { state ->
        updatePollingState(state.allChangeRequests, state.isFollower)
        val statuses = state.allChangeRequests.associate { it.id to it.status }
        val previous = previousRequestStatuses
        if (state.isFollower && previous != null && statuses.any { (id, status) ->
                status == "COMPLETED" && previous[id] != "COMPLETED"
            }) {
            userMessageFlow.value = "Main completed your meal change request."
        }
        previousRequestStatuses = statuses
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MealPlannerUiState(selectedDate = todayIsoDate, isFollower = appRoleResolver.isFollower())
    )

    fun submitMealChangeRequest(mealId: String, requestText: String) {
        viewModelScope.launch {
            try {
                mealChangeRequestRepository.submitRequest(mealId, requestText)
                userMessageFlow.value = if (appRoleResolver.isFollowerAsync()) {
                    "Change request queued for Main. It will send when connected."
                } else {
                    "Change request saved"
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                userMessageFlow.value = e.message ?: "Invalid meal change request"
            } catch (e: IllegalStateException) {
                userMessageFlow.value = e.message ?: "Meal change requests are not available"
            } catch (e: Exception) {
                rethrowIfCancelled()
                android.util.Log.e("MealPlannerViewModel", "Failed to submit meal change request", e)
                userMessageFlow.value = "Could not save the meal change request. Please try again."
            }
        }
    }

    fun beginAiAdjustment(requestId: String, onStarted: () -> Unit) {
        // Opening the editor is not yet a commitment to start AI work. Mark IN_PROGRESS
        // only when the Main user sends the edited request from the dialog.
        if (uiState.value.allChangeRequests.none { it.id == requestId }) {
            userMessageFlow.value = "This meal change request is no longer available."
            return
        }
        onStarted()
    }

    fun updateRequestStatus(requestId: String, status: String, mainResponse: String?) {
        viewModelScope.launch {
            try {
                mealChangeRequestRepository.updateRequestStatus(requestId, status, mainResponse)
                userMessageFlow.value = "Request status updated: $status"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                userMessageFlow.value = e.message ?: "Invalid request status"
            } catch (e: IllegalStateException) {
                userMessageFlow.value = e.message ?: "Cannot update request status"
            } catch (e: Exception) {
                rethrowIfCancelled()
                android.util.Log.e("MealPlannerViewModel", "Failed to update meal request status", e)
                userMessageFlow.value = "Could not update the request. Please try again."
            }
        }
    }

    fun onEvent(event: MealPlannerUiEvent) {
        when (event) {
            is MealPlannerUiEvent.SelectDate -> selectedDateFlow.value = event.date
            is MealPlannerUiEvent.RateMeal -> rateMeal(event.mealId, event.rating)
            is MealPlannerUiEvent.SelectTab -> activeTabFlow.value = event.tab
            is MealPlannerUiEvent.RequestAddMeal -> {
                mealToAddOrEditFlow.value = null
                showAddDialogFlow.value = true
            }
            is MealPlannerUiEvent.RequestEditMeal -> {
                mealToAddOrEditFlow.value = event.mealWithIngredients
                showAddDialogFlow.value = true
            }
            is MealPlannerUiEvent.DismissAddEditDialog -> {
                mealToAddOrEditFlow.value = null
                showAddDialogFlow.value = false
            }
            is MealPlannerUiEvent.SaveMeal -> saveMeal(event.meal, event.ingredients)
            is MealPlannerUiEvent.RequestAddPart -> {
                val template = Meal(
                    id = java.util.UUID.randomUUID().toString(),
                    date = event.meal.date,
                    mealType = event.meal.mealType,
                    title = "",
                    servings = event.meal.servings,
                    batchPortions = event.meal.servings,
                    immediatePortions = event.meal.servings,
                    parentMealId = event.meal.id
                )
                mealToAddOrEditFlow.value = MealWithIngredients(template, emptyList())
                showAddDialogFlow.value = true
            }
            is MealPlannerUiEvent.MovePart -> movePart(event.mealId, event.date)
            is MealPlannerUiEvent.DeleteMeal -> deleteMeal(event.mealId)
            is MealPlannerUiEvent.ChangeMealSlot -> changeMealSlot(event.mealId, event.mealType)
            is MealPlannerUiEvent.RequestCookMeal -> mealToCookFlow.value = event.mealWithIngredients
            is MealPlannerUiEvent.DismissCookDialog -> mealToCookFlow.value = null
            is MealPlannerUiEvent.ConfirmCookMeal -> cookMeal(
                event.mealId,
                event.actualIngredientOverrides,
                event.substitutions,
                event.leftoverStorageLocation
            )
            is MealPlannerUiEvent.SkipMeal -> skipMeal(event.mealId)
            is MealPlannerUiEvent.CancelMeal -> cancelMeal(event.mealId)
            MealPlannerUiEvent.ClearUserMessage -> userMessageFlow.value = null
        }
    }

    private fun saveMeal(meal: Meal, ingredients: List<MealIngredient>) {
        viewModelScope.launch {
            isLoadingFlow.value = true
            val existing = mealRepository.getMealWithIngredients(meal.id)
            val result = if (existing != null) {
                mealDomainService.replaceMeal(meal.id, meal, ingredients)
            } else {
                mealDomainService.createPlannedMeal(meal, ingredients)
            }
            isLoadingFlow.value = false

            when (result) {
                is DomainResult.Success -> {
                    userMessageFlow.value = "Meal saved successfully"
                    mealToAddOrEditFlow.value = null
                    showAddDialogFlow.value = false
                }
                is DomainResult.Failure -> {
                    userMessageFlow.value = formatDomainError(result.error)
                }
            }
        }
    }

    private fun movePart(mealId: String, date: String) {
        viewModelScope.launch {
            val result = mealDomainService.moveMeal(mealId, date)
            if (result is DomainResult.Failure) userMessageFlow.value = formatDomainError(result.error)
        }
    }

    private fun rateMeal(mealId: String, rating: com.example.chatgpt_mealplanner.core.model.MealRating?) {
        viewModelScope.launch {
            mealRepository.setMealRating(mealId, rating)
            recentCookedRefreshFlow.value++
        }
    }

    private fun changeMealSlot(mealId: String, mealType: com.example.chatgpt_mealplanner.core.model.MealType) {
        viewModelScope.launch {
            when (val result = mealDomainService.changeMealSlot(mealId, mealType)) {
                is DomainResult.Success<*> -> userMessageFlow.value = "Moved to ${mealType.name.lowercase()}"
                is DomainResult.Failure -> userMessageFlow.value = formatDomainError(result.error)
            }
        }
    }

    /** Pantry items that can be cooked with, for picking one when a recipe's wording doesn't match anything. */
    suspend fun pantryItems(): List<com.example.chatgpt_mealplanner.core.model.InventoryItem> =
        inventoryRepository?.getAllItems()?.first().orEmpty().filter {
            it.status in listOf(
                com.example.chatgpt_mealplanner.core.model.ItemStatus.AVAILABLE,
                com.example.chatgpt_mealplanner.core.model.ItemStatus.LOW,
                com.example.chatgpt_mealplanner.core.model.ItemStatus.USE_SOON
            )
        }

    /** Remembers that a recipe's wording and a pantry item are the same thing, so it matches from now on. */
    fun rememberSameIngredient(recipeName: String, pantryName: String) {
        ingredientAliases?.add(recipeName, pantryName)
    }

    /** What is in stock for each ingredient of a meal (by ingredient id), for the cooking screen; ingredients with no known stock are left out. */
    suspend fun stockFor(ingredients: List<com.example.chatgpt_mealplanner.core.model.MealIngredient>): Map<String, Double> =
        ingredients.mapNotNull { ing -> mealDomainService.availableStock(ing)?.let { ing.id to it } }.toMap()

    private fun deleteMeal(mealId: String) {
        viewModelScope.launch {
            isLoadingFlow.value = true
            val result = mealDomainService.deletePlannedMeal(mealId)
            isLoadingFlow.value = false

            when (result) {
                is DomainResult.Success<*> -> userMessageFlow.value = "Meal deleted"
                is DomainResult.Failure -> userMessageFlow.value = formatDomainError(result.error)
            }
        }
    }

    private fun cookMeal(
        mealId: String,
        overrides: List<ActualIngredientOverride>,
        substitutions: List<IngredientSubstitution>,
        leftoverStorageLocation: StorageLocation?
    ) {
        viewModelScope.launch {
            isLoadingFlow.value = true
            val notCompared = mealDomainService.stockNotCompared(mealId, overrides, substitutions)
            val result = mealDomainService.markMealCooked(
                mealId = mealId,
                actualIngredientOverrides = overrides,
                substitutions = substitutions,
                leftoverStorageLocation = leftoverStorageLocation ?: StorageLocation.FREEZER
            )
            isLoadingFlow.value = false
            mealToCookFlow.value = null

            when (result) {
                is DomainResult.Success<*> -> userMessageFlow.value = "Meal cooked successfully! Inventory deducted." +
                    notCompared.joinToString("") { " $it" }
                is DomainResult.Failure -> userMessageFlow.value = formatDomainError(result.error)
            }
        }
    }

    private fun skipMeal(mealId: String) {
        viewModelScope.launch {
            isLoadingFlow.value = true
            val result = mealDomainService.markMealSkipped(mealId)
            isLoadingFlow.value = false

            when (result) {
                is DomainResult.Success<*> -> userMessageFlow.value = "Meal skipped"
                is DomainResult.Failure -> userMessageFlow.value = formatDomainError(result.error)
            }
        }
    }

    private fun cancelMeal(mealId: String) {
        viewModelScope.launch {
            isLoadingFlow.value = true
            val result = mealDomainService.markMealCancelled(mealId)
            isLoadingFlow.value = false

            when (result) {
                is DomainResult.Success<*> -> userMessageFlow.value = "Meal cancelled"
                is DomainResult.Failure -> userMessageFlow.value = formatDomainError(result.error)
            }
        }
    }

    private fun formatDomainError(error: DomainError): String {
        return when (error) {
            is DomainError.InsufficientQuantity -> "Not enough ${error.displayName ?: "of an ingredient"}: the recipe needs ${com.example.chatgpt_mealplanner.core.util.formatQuantityNumber(error.requested)} ${error.unit?.name?.lowercase() ?: ""}, you have ${com.example.chatgpt_mealplanner.core.util.formatQuantityNumber(error.available)}. Add some to your pantry, or change the amount when cooking."
            is DomainError.InvalidUnitConversion -> "Unit conversion error between ${error.from} and ${error.to}."
            is DomainError.NeedsConfirmation -> "Confirmation required for ${error.displayName}."
            is DomainError.DuplicateOperation -> "Already completed: ${error.message}"
            is DomainError.TransactionFailed -> "Transaction error: ${error.cause}"
            is DomainError.ItemNotFound -> "Item not found: ${error.itemId}"
            is DomainError.InvalidQuantity -> "Invalid quantity: ${error.quantity}"
            is DomainError.ItemNotUsable -> "Item not available: ${error.itemId}"
        }
    }

    private fun logDiagnostic(tag: String, message: String) {
        if (!com.example.chatgpt_mealplanner.BuildConfig.DEBUG) return
        println("[$tag] $message")
        try {
            android.util.Log.d(tag, message)
        } catch (_: Throwable) {
            // Unstubbed in JVM unit tests
        }
    }

    /**
     * Called by the planner screen's lifecycle observer. Polling is allowed only while
     * this screen is started and the current device is enrolled as a Follower.
     */
    fun setPlannerForeground(isForeground: Boolean) {
        isPlannerForeground = isForeground
        updatePollingState(latestPollingRequests, latestIsFollower)
    }

    fun updatePollingState(
        requests: List<com.example.chatgpt_mealplanner.core.database.entity.MealChangeRequestEntity>,
        isFollower: Boolean,
        pollIntervalMs: Long = 5000L
    ) {
        latestPollingRequests = requests
        latestIsFollower = isFollower
        // Keep polling through ACCEPTED and IN_PROGRESS: Main may still be composing
        // or saving the response, and those canonical status/response updates must reach
        // the Follower without requiring a manual sync.
        val hasPollableRequest = isPlannerForeground &&
            isFollower &&
            requests.any { it.status in POLLABLE_REQUEST_STATUSES }
        if (hasPollableRequest) {
            if (pollingJob == null || pollingJob?.isActive == false) {
                startPolling(pollIntervalMs)
            }
        } else {
            stopPolling()
        }
    }

    fun startPolling(pollIntervalMs: Long = 5000L, maxTicks: Int = 60) {
        if (followerSyncScheduler == null || context == null) return
        pollingJob?.cancel()
        pollingJob = viewModelScope.launch {
            try {
                var ticks = 0
                while (isActive && ticks < maxTicks) {
                    delay(pollIntervalMs)
                    ticks++
                    val currentRequests = mealChangeRequestRepository.observeAllRequests().firstOrNull() ?: emptyList()
                    val hasAwaiting = currentRequests.any { it.status in POLLABLE_REQUEST_STATUSES }
                    if (hasAwaiting) {
                        triggerFollowerSync()
                    } else {
                        break
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Expected when job is cancelled
            }
        }
    }

    fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
    }

    fun triggerFollowerSync() {
        val scheduler = followerSyncScheduler ?: return
        val ctx = context ?: return
        scheduler.scheduleSyncWorkNonBlocking(ctx, "AUTO_SYNC")
    }

    override fun onCleared() {
        super.onCleared()
        stopPolling()
    }

    companion object {
        val AWAITING_MAIN_STATUSES = setOf("QUEUED", "PENDING", "DISCUSSED", "SYNC_FAILED")
        val POLLABLE_REQUEST_STATUSES = AWAITING_MAIN_STATUSES + setOf("ACCEPTED", "IN_PROGRESS")
    }
}
