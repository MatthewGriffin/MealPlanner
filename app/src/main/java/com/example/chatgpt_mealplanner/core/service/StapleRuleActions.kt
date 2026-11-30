package com.example.chatgpt_mealplanner.core.service

import com.example.chatgpt_mealplanner.core.model.DomainResult
import com.example.chatgpt_mealplanner.core.model.InventoryItem
import com.example.chatgpt_mealplanner.core.repository.StapleRuleRepository
import com.example.chatgpt_mealplanner.core.util.StapleDraft
import com.example.chatgpt_mealplanner.core.util.StapleForm
import com.example.chatgpt_mealplanner.core.util.StapleSetup

/** Saving and deleting staple rules, keeping the pantry's stars in step with them. */
class StapleRuleActions(
    private val rules: StapleRuleRepository,
    private val inventory: InventoryDomainService?
) {
    suspend fun save(draft: StapleDraft, form: StapleForm): DomainResult<Unit> {
        var rule = draft.rule
        val itemId = draft.itemId
        if (itemId != null) {
            val marked = inventory?.setStapleStatus(itemId, true)
            if (marked is DomainResult.Failure) return marked
            // Marking the item made (or switched back on) its rule: the user's values go onto that one.
            rules.getStapleRuleByCanonicalIngredientId(rule.canonicalIngredientId)?.let { rule = rule.copy(id = it.id, createdAt = it.createdAt) }
            draft.replacesRuleId?.let { rules.deleteStapleRule(it) }
        }
        rules.saveStapleRule(StapleSetup.apply(rule, form).copy(archivedByMerge = false))
        return DomainResult.Success(Unit)
    }

    /** The pantry items the rule was for lose their star too, so nothing looks like a staple without a rule. */
    suspend fun delete(ruleId: String, canonicalId: String?, pantry: List<InventoryItem>) {
        if (canonicalId != null) {
            pantry.filter { it.staple && StapleSetup.canonicalIdOf(it) == canonicalId }
                .forEach { inventory?.setStapleStatus(it.id, false) }
        }
        rules.deleteStapleRule(ruleId)
    }
}
