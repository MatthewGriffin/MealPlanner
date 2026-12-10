package com.example.chatgpt_mealplanner.core.ai.validator

import com.example.chatgpt_mealplanner.contract.IngredientAvailability
import com.example.chatgpt_mealplanner.contract.MealProposal
import com.example.chatgpt_mealplanner.contract.RecipeValidationStatus
import com.example.chatgpt_mealplanner.contract.ValidatedMealProposal
import com.example.chatgpt_mealplanner.contract.ValidatedProposedIngredient
import com.example.chatgpt_mealplanner.core.database.dao.InventoryDao
import com.example.chatgpt_mealplanner.core.database.dao.MealDao
import com.example.chatgpt_mealplanner.core.database.entity.toDomainModel
import com.example.chatgpt_mealplanner.core.model.ItemStatus
import com.example.chatgpt_mealplanner.core.model.QuantityConfidence
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import com.example.chatgpt_mealplanner.core.model.parseQuantityUnit
import com.example.chatgpt_mealplanner.core.util.UnitConverter
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RecipeValidator @Inject constructor(
    private val inventoryDao: InventoryDao,
    private val mealDao: MealDao,
    private val cookingPreferences: com.example.chatgpt_mealplanner.core.repository.CookingPreferencesSource =
        com.example.chatgpt_mealplanner.core.repository.NoCookingPreferences
) {

    /** What Claude should fix. A recipe with no steps has no method for the wording checks to read. */
    suspend fun correctionsNeeded(proposal: MealProposal): List<String> {
        val preferences = cookingPreferences.current()
        val checks = com.example.chatgpt_mealplanner.core.ai.validation.RecipeOfferChecks
        fun check(recipe: MealProposal): List<String> {
            val queries = if (recipe.steps.isEmpty()) emptyList() else checks.queries(recipe, recipe.methodText(), preferences)
            return checks.problems(recipe, preferences) + queries
        }
        return (check(proposal) + proposal.parts.flatMap { part -> check(part.asProposal(proposal)).map { "${part.title}: $it" } }).distinct()
    }

    private fun MealProposal.methodText() = steps.joinToString("\n") { it.instruction }

    suspend fun validateProposal(proposal: MealProposal): ValidatedMealProposal {
        val whole = validateRecipe(proposal)
        if (proposal.parts.isEmpty()) return whole
        val parts = proposal.parts.map { it.title to validateRecipe(it.asProposal(proposal)) }
        val issues = whole.issues + parts.flatMap { (title, part) -> part.issues.map { "$title: $it" } }
        // Making the same Yorkshire puddings again is not a repeated dinner.
        val warnings = whole.warnings + parts.flatMap { (title, part) ->
            part.warnings.filterNot { it.startsWith("You have cooked") }.map { "$title: $it" }
        }
        return whole.copy(
            shoppingNeeded = whole.shoppingNeeded || parts.any { it.second.shoppingNeeded },
            status = when {
                issues.isNotEmpty() -> RecipeValidationStatus.INVALID
                warnings.isNotEmpty() -> RecipeValidationStatus.VALID_WITH_WARNINGS
                else -> RecipeValidationStatus.VALID
            },
            issues = issues,
            warnings = warnings,
            partIngredients = parts.map { it.second.validatedIngredients }
        )
    }

    private suspend fun validateRecipe(proposal: MealProposal): ValidatedMealProposal {
        val issues = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val preferences = cookingPreferences.current()

        if (proposal.servings <= 0) {
            issues.add("Servings must be greater than 0.")
        }

        if (proposal.batchPortions != proposal.immediatePortions + proposal.leftoverPortions) {
            issues.add("Batch portions (${proposal.batchPortions}) must equal immediate portions (${proposal.immediatePortions}) plus leftover portions (${proposal.leftoverPortions}).")
        }

        if (proposal.ingredients.isEmpty()) {
            issues.add("Recipe must contain at least one ingredient.")
        }

        val allInventory = inventoryDao.getAllItems().first().map { it.toDomainModel() }
        val usableInventory = allInventory.filter { it.status in listOf(ItemStatus.AVAILABLE, ItemStatus.LOW, ItemStatus.USE_SOON) }

        val validatedIngredients = mutableListOf<ValidatedProposedIngredient>()
        var shoppingNeeded = false

        proposal.ingredients.forEach { ing ->
            issues.addAll(com.example.chatgpt_mealplanner.core.ai.validation.DietaryRules.conflicts(ing.displayName, preferences))
            ing.substitute?.let { swap ->
                com.example.chatgpt_mealplanner.core.ai.validation.DietaryRules.conflicts(swap, preferences)
                    .forEach { warnings.add("Don't use the suggested swap: $it") }
            }
            if (com.example.chatgpt_mealplanner.core.ai.validation.DietaryRules.isDisliked(ing.displayName, preferences)) {
                warnings.add("'${ing.displayName}' is on your dislikes list.")
            }
            val parsedUnit = parseQuantityUnit(ing.unit)
            if (com.example.chatgpt_mealplanner.core.ai.validation.RecipeOfferChecks.isVague(ing.displayName)) {
                issues.add("Ingredient '${ing.displayName}' is too vague to shop for. Name the specific ingredient or blend.")
            }
            if (ing.quantity <= 0.0) {
                issues.add("Ingredient '${ing.displayName}' quantity must be greater than 0.")
            }

            val byId = if (ing.canonicalIngredientId != null) {
                allInventory.filter { it.canonicalIngredientId == ing.canonicalIngredientId }
            } else emptyList()
            val matchingLots = byId.ifEmpty {
                allInventory.filter {
                    it.displayName.equals(ing.displayName, ignoreCase = true) ||
                        com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matches(it.displayName, ing.displayName) ||
                        (it.category == com.example.chatgpt_mealplanner.core.model.FoodCategory.KITS_MIXES &&
                            com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matchesKit(it.displayName, ing.displayName))
                }
            }
            val hasUncertain = matchingLots.any {
                it.status == ItemStatus.NEEDS_CONFIRMATION ||
                    (it.status in listOf(ItemStatus.AVAILABLE, ItemStatus.LOW, ItemStatus.USE_SOON) &&
                        it.quantityConfidence == QuantityConfidence.UNKNOWN)
            }
            val usableMatchingLots = matchingLots.filter {
                it.status in listOf(ItemStatus.AVAILABLE, ItemStatus.LOW, ItemStatus.USE_SOON)
            }

            var ownedTotal = 0.0
            var stockInIncompatibleUnit = false
            usableMatchingLots.forEach { lot ->
                val qty = lot.quantity ?: 0.0
                val converted = UnitConverter.convert(qty, lot.quantityUnit ?: parsedUnit, parsedUnit, lot.packSize, lot.packSizeUnit).getOrNull()
                if (converted == null && qty > 0.0) stockInIncompatibleUnit = true
                ownedTotal += converted ?: 0.0
            }


            val availability = when {
                // Packs against grams can't be compared: ask the user to check instead of guessing either way.
                hasUncertain || stockInIncompatibleUnit -> IngredientAvailability.UNCERTAIN
                ownedTotal >= ing.quantity -> IngredientAvailability.AVAILABLE
                ownedTotal > 0.0 -> IngredientAvailability.PARTIAL
                else -> IngredientAvailability.MISSING
            }

            if (availability in listOf(IngredientAvailability.PARTIAL, IngredientAvailability.MISSING)) {
                shoppingNeeded = true
            }

            validatedIngredients.add(
                ValidatedProposedIngredient(
                    ingredient = ing,
                    availability = availability,
                    ownedQuantity = if (ownedTotal > 0.0) ownedTotal else null,
                    ownedUnit = if (ownedTotal > 0.0) parsedUnit.name else null
                )
            )

            // Rule check: Frozen vegetable preference
            val nameLower = ing.displayName.lowercase()
            if (nameLower.contains("fresh") && (nameLower.contains("broccoli") || nameLower.contains("peas") || nameLower.contains("spinach"))) {
                val hasFrozenEquivalent = usableInventory.any {
                    it.displayName.lowercase().contains("frozen") && it.displayName.lowercase().contains(nameLower.replace("fresh", "").trim())
                }
                if (hasFrozenEquivalent) {
                    warnings.add("You own frozen ${ing.displayName.replace("Fresh", "").trim()} in inventory. Consider using frozen vegetables before buying fresh.")
                }
            }

            // Rule check: Garlic powder preference
            if (nameLower.contains("fresh garlic") || nameLower.equals("garlic")) {
                val hasGarlicPowder = usableInventory.any { it.displayName.lowercase().contains("garlic powder") }
                if (hasGarlicPowder) {
                    warnings.add("Garlic powder is owned in inventory. Consider using garlic powder unless fresh garlic materially improves the dish.")
                }
            }
        }

        // Whatever Claude was asked to correct and didn't.
        if (proposal.steps.isNotEmpty()) {
            warnings.addAll(com.example.chatgpt_mealplanner.core.ai.validation.RecipeOfferChecks.warnings(proposal, proposal.methodText()))
        }

        // Rule check: 14-day repetition penalty
        val fourteenDaysAgo = System.currentTimeMillis() - (14 * 24 * 60 * 60 * 1000L)
        val recentCooked = mealDao.getRecentCookedMeals(fourteenDaysAgo)
        val matchingTitleInPastWeek = recentCooked.any {
            it.meal.title.equals(proposal.title, ignoreCase = true)
        }
        if (matchingTitleInPastWeek) {
            warnings.add("You have cooked '${proposal.title}' within the last 14 days. Consider varying your meal plan.")
        }

        val status = when {
            issues.isNotEmpty() -> RecipeValidationStatus.INVALID
            warnings.isNotEmpty() -> RecipeValidationStatus.VALID_WITH_WARNINGS
            else -> RecipeValidationStatus.VALID
        }

        // Don't suggest buying an extra the household already owns (fresh coriander when dried coriander is in stock).
        val ownedNames = usableInventory.map { it.displayName }
        val extras = proposal.worthAdding.filterNot { idea ->
            val name = idea.substringBefore(':')
            ownedNames.any { com.example.chatgpt_mealplanner.core.util.IngredientNameMatcher.matches(it, name) }
        }

        return ValidatedMealProposal(
            proposal = proposal.copy(worthAdding = extras),
            validatedIngredients = validatedIngredients,
            shoppingNeeded = shoppingNeeded,
            status = status,
            issues = issues,
            warnings = warnings
        )
    }
}
