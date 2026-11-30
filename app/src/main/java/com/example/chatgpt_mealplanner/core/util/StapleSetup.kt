package com.example.chatgpt_mealplanner.core.util

import com.example.chatgpt_mealplanner.core.model.InventoryItem
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import com.example.chatgpt_mealplanner.core.model.StapleRule
import com.example.chatgpt_mealplanner.core.model.StapleRuleMode
import java.util.UUID

/** What the user typed in the staple editor. */
data class StapleForm(
    val name: String,
    val mode: StapleRuleMode,
    val unit: QuantityUnit,
    val threshold: String,
    val target: String
)

/** A staple rule being set up or changed, and where it came from. */
data class StapleDraft(
    val rule: StapleRule,
    /** The pantry item being marked as a staple; it is only marked when the rule is saved. */
    val itemId: String? = null,
    /** A rule typed by name that this one takes over, now that the item is in the pantry. */
    val replacesRuleId: String? = null
)

object StapleSetup {
    /** A rule for something that isn't a particular pantry item: it counts any pantry item of that name. */
    const val BY_NAME = "name:"

    private val COUNTED = setOf(QuantityUnit.PACK, QuantityUnit.TIN, QuantityUnit.BOTTLE, QuantityUnit.BAG, QuantityUnit.UNIT, QuantityUnit.SLICE)

    /** What an "amount" rule can be measured in. */
    val MEASURES = listOf(QuantityUnit.GRAM, QuantityUnit.KILOGRAM, QuantityUnit.MILLILITRE, QuantityUnit.LITRE)

    fun isCounted(unit: QuantityUnit) = unit in COUNTED

    /**
     * The form after changing how the staple is tracked. Amounts of one kind make no sense as the other, so the numbers
     * start again, and an "amount" rule gets a unit that measures something.
     */
    fun switchMode(form: StapleForm, mode: StapleRuleMode): StapleForm {
        if (mode == form.mode) return form
        val unit = if (mode == StapleRuleMode.QUANTITY && form.unit !in MEASURES) QuantityUnit.GRAM else form.unit
        return form.copy(mode = mode, unit = unit, threshold = "", target = "")
    }

    /** Where the editor starts for something held in [unit]. The user sees these and can change them before saving. */
    fun suggested(unit: QuantityUnit, name: String, canonicalId: String): StapleRule {
        val counted = unit in COUNTED
        val big = unit == QuantityUnit.KILOGRAM || unit == QuantityUnit.LITRE
        return StapleRule(
            id = UUID.randomUUID().toString(),
            canonicalIngredientId = canonicalId,
            displayName = name,
            mode = if (counted) StapleRuleMode.PACK_COUNT else StapleRuleMode.QUANTITY,
            thresholdQuantity = if (counted) null else if (big) 0.2 else 200.0,
            thresholdUnit = unit,
            targetQuantity = if (counted) null else when (unit) { QuantityUnit.KILOGRAM -> 0.5; QuantityUnit.LITRE -> 1.0; else -> 500.0 },
            targetUnit = unit,
            thresholdPackCount = if (counted) 1 else null,
            targetPackCount = if (counted) 4 else null
        )
    }

    fun canonicalIdOf(item: InventoryItem): String = item.canonicalIngredientId?.takeIf { it.isNotBlank() } ?: "item_${item.id}"

    /** The editor for marking [item]: its old rule if it had one, else a name rule for it, else suggested values. */
    fun draftFor(item: InventoryItem, rules: List<StapleRule>): StapleDraft {
        val canonicalId = canonicalIdOf(item)
        rules.firstOrNull { it.canonicalIngredientId == canonicalId }?.let { return StapleDraft(it.copy(enabled = true), item.id) }
        val named = rules.firstOrNull {
            it.canonicalIngredientId.startsWith(BY_NAME) && IngredientNameMatcher.matches(it.displayName, item.displayName)
        }
        if (named != null) {
            return StapleDraft(
                named.copy(id = UUID.randomUUID().toString(), canonicalIngredientId = canonicalId, displayName = item.displayName, enabled = true),
                item.id, replacesRuleId = named.id
            )
        }
        return StapleDraft(suggested(item.quantityUnit ?: QuantityUnit.GRAM, item.displayName, canonicalId), item.id)
    }

    /** A blank rule for something typed by name. */
    fun newByName(): StapleDraft = StapleDraft(suggested(QuantityUnit.PACK, "", BY_NAME + UUID.randomUUID()))

    fun formOf(rule: StapleRule): StapleForm {
        val packs = rule.mode == StapleRuleMode.PACK_COUNT
        return StapleForm(
            name = rule.displayName,
            mode = rule.mode,
            unit = rule.targetUnit ?: rule.thresholdUnit ?: QuantityUnit.GRAM,
            threshold = if (packs) (rule.thresholdPackCount ?: 1).toString() else rule.thresholdQuantity?.let(::formatQuantityNumber).orEmpty(),
            target = if (packs) (rule.targetPackCount ?: 4).toString() else rule.targetQuantity?.let(::formatQuantityNumber).orEmpty()
        )
    }

    /** Why the form can't be saved, or null if it can. */
    fun problem(form: StapleForm): String? {
        if (form.name.isBlank()) return "Give the staple a name."
        val packs = form.mode == StapleRuleMode.PACK_COUNT
        fun read(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0.0 && (!packs || it % 1.0 == 0.0) }
        val low = read(form.threshold)
        val target = read(form.target)
        if (low == null || target == null) return if (packs) "Enter whole numbers of packs." else "Enter both amounts."
        if (target <= low) return "The amount to top up to must be more than the amount that triggers buying."
        return null
    }

    /** [rule] with the form's values. Only call when [problem] is null. */
    fun apply(rule: StapleRule, form: StapleForm, now: Long = System.currentTimeMillis()): StapleRule {
        val packs = form.mode == StapleRuleMode.PACK_COUNT
        fun read(text: String) = text.trim().replace(',', '.').toDouble()
        // A pack rule's unit is what its shopping line says, so it must count things: "3 pack", never "3 litre".
        val packUnit = (rule.targetUnit ?: rule.thresholdUnit)?.takeIf { it in COUNTED } ?: QuantityUnit.PACK
        return rule.copy(
            displayName = form.name.trim(),
            mode = form.mode,
            thresholdQuantity = if (packs) null else read(form.threshold),
            targetQuantity = if (packs) null else read(form.target),
            thresholdUnit = if (packs) packUnit else form.unit,
            targetUnit = if (packs) packUnit else form.unit,
            thresholdPackCount = if (packs) read(form.threshold).toInt() else null,
            targetPackCount = if (packs) read(form.target).toInt() else null,
            updatedAt = now
        )
    }
}
