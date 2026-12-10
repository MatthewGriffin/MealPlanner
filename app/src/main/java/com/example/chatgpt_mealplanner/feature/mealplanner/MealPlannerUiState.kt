package com.example.chatgpt_mealplanner.feature.mealplanner

import com.example.chatgpt_mealplanner.core.model.ActualIngredientOverride
import com.example.chatgpt_mealplanner.core.model.IngredientSubstitution
import com.example.chatgpt_mealplanner.core.model.Meal
import com.example.chatgpt_mealplanner.core.model.MealIngredient
import com.example.chatgpt_mealplanner.core.model.MealWithIngredients
import com.example.chatgpt_mealplanner.core.model.StorageLocation
import com.example.chatgpt_mealplanner.core.database.entity.MealChangeRequestEntity

enum class MealPlannerTab(val displayName: String) {
    PLANNER("Meal Plan"),
    HISTORY("History")
}

data class MealPlannerUiState(
    val mealsForSelectedDate: List<MealWithIngredients> = emptyList(),
    val recentCookedMeals: List<MealWithIngredients> = emptyList(),
    val allChangeRequests: List<com.example.chatgpt_mealplanner.core.database.entity.MealChangeRequestEntity> = emptyList(),
    val isFollower: Boolean = false,
    val selectedDate: String = "", // Populated dynamically with today's ISO date YYYY-MM-DD
    val activeTab: MealPlannerTab = MealPlannerTab.PLANNER,
    val isLoading: Boolean = false,
    val isMealPlanLoading: Boolean = true,
    val userMessage: String? = null,
    val mealToCook: MealWithIngredients? = null,
    val mealToAddOrEdit: MealWithIngredients? = null,
    val showAddDialog: Boolean = false,
    val mealTitleMap: Map<String, String> = emptyMap(),
    /** Meals made of parts and the parts themselves, on any date. */
    val linkedMeals: List<MealWithIngredients> = emptyList()
) {
    fun findMeal(mealId: String): MealWithIngredients? =
        (mealsForSelectedDate + linkedMeals + recentCookedMeals).firstOrNull { it.meal.id == mealId }

    fun partsOf(mealId: String): List<MealWithIngredients> =
        linkedMeals.filter { it.meal.parentMealId == mealId }.sortedBy { it.meal.date }
}

internal fun requestsForExistingMealIds(
    requests: List<MealChangeRequestEntity>,
    existingMealIds: Set<String>
): List<MealChangeRequestEntity> = requests.filter { it.mealId in existingMealIds }

sealed interface MealPlannerUiEvent {
    /** A null rating clears it. */
    data class RateMeal(val mealId: String, val rating: com.example.chatgpt_mealplanner.core.model.MealRating?) : MealPlannerUiEvent
    data class SelectDate(val date: String) : MealPlannerUiEvent
    data class SelectTab(val tab: MealPlannerTab) : MealPlannerUiEvent
    object RequestAddMeal : MealPlannerUiEvent
    data class RequestEditMeal(val mealWithIngredients: MealWithIngredients) : MealPlannerUiEvent
    data class SaveMeal(val meal: Meal, val ingredients: List<MealIngredient>) : MealPlannerUiEvent
    /** Opens the add dialog for a new part of [meal]. */
    data class RequestAddPart(val meal: Meal) : MealPlannerUiEvent
    data class MovePart(val mealId: String, val date: String) : MealPlannerUiEvent
    data class DeleteMeal(val mealId: String) : MealPlannerUiEvent
    data class ChangeMealSlot(val mealId: String, val mealType: com.example.chatgpt_mealplanner.core.model.MealType) : MealPlannerUiEvent
    data class RequestCookMeal(val mealWithIngredients: MealWithIngredients) : MealPlannerUiEvent
    data class ConfirmCookMeal(
        val mealId: String,
        val actualIngredientOverrides: List<ActualIngredientOverride> = emptyList(),
        val substitutions: List<IngredientSubstitution> = emptyList(),
        val leftoverStorageLocation: StorageLocation? = null
    ) : MealPlannerUiEvent
    data class SkipMeal(val mealId: String) : MealPlannerUiEvent
    data class CancelMeal(val mealId: String) : MealPlannerUiEvent
    object DismissCookDialog : MealPlannerUiEvent
    object DismissAddEditDialog : MealPlannerUiEvent
    object ClearUserMessage : MealPlannerUiEvent
}
