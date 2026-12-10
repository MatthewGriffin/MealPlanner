package com.example.chatgpt_mealplanner.core.util

import com.example.chatgpt_mealplanner.contract.MealPart
import com.example.chatgpt_mealplanner.contract.MealProposal
import com.example.chatgpt_mealplanner.core.model.Meal
import com.example.chatgpt_mealplanner.core.model.MealIngredient
import com.example.chatgpt_mealplanner.core.model.parseQuantityUnit
import java.time.LocalDate
import java.util.UUID

/** Turns the parts of a proposed meal into planned meals of their own, linked to it. */
object MealParts {
    const val MOST_DAYS_AHEAD = 3

    /** The day a part is made: [daysAhead] before the meal, but never in the past. */
    fun dateFor(mealDate: String, daysAhead: Int, today: LocalDate = LocalDate.now()): String {
        val meal = runCatching { LocalDate.parse(mealDate) }.getOrNull() ?: return mealDate
        val wanted = meal.minusDays(daysAhead.coerceIn(0, MOST_DAYS_AHEAD).toLong())
        return minOf(meal, maxOf(wanted, today)).toString()
    }

    fun ingredientsFor(mealId: String, part: MealPart): List<MealIngredient> = part.ingredients.map {
        MealIngredient(
            id = UUID.randomUUID().toString(),
            mealId = mealId,
            canonicalIngredientId = it.canonicalIngredientId,
            displayName = it.displayName,
            plannedQuantity = it.quantity,
            plannedUnit = parseQuantityUnit(it.unit),
            optional = it.optional,
            substitutionAllowed = it.substitutionAllowed
        )
    }

    fun build(meal: Meal, proposal: MealProposal, today: LocalDate = LocalDate.now()): List<Pair<Meal, List<MealIngredient>>> =
        proposal.parts.map { part ->
            val id = UUID.randomUUID().toString()
            Meal(
                id = id,
                date = dateFor(meal.date, part.daysAhead, today),
                mealType = meal.mealType,
                title = part.title,
                servings = meal.servings,
                batchPortions = meal.servings,
                immediatePortions = meal.servings,
                instructions = part.asProposal(proposal).savedInstructions(),
                parentMealId = meal.id
            ) to ingredientsFor(id, part)
        }
}
