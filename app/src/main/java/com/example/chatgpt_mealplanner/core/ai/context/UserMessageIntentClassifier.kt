package com.example.chatgpt_mealplanner.core.ai.context

import com.example.chatgpt_mealplanner.core.ai.pending.PendingAiMutation

enum class UserMessageIntentClass {
    CONFIRM_PENDING_MUTATION,
    ANSWER_TO_PENDING_CLARIFICATION,
    FOLLOW_UP_TO_ACTIVE_PROPOSAL,
    NEW_READ_OR_PROPOSAL_REQUEST,
    NEW_MUTATION_REQUEST,
    CANCEL_PENDING,
    AMBIGUOUS
}

object UserMessageIntentClassifier {

    fun classify(
        userMessageText: String,
        pendingMutation: PendingAiMutation?,
        hasActiveProposal: Boolean = false
    ): UserMessageIntentClass {
        val lower = userMessageText.lowercase().trim()

        if (isNegativeConfirmation(lower, pendingMutation)) {
            return UserMessageIntentClass.CANCEL_PENDING
        }

        if (pendingMutation != null && isAffirmativeConfirmation(lower)) {
            return UserMessageIntentClass.CONFIRM_PENDING_MUTATION
        }

        val isNewProposalRequest = lower.contains("new recipe") ||
                lower.contains("another recipe") ||
                lower.contains("different recipe") ||
                lower.contains("something different") ||
                lower.contains("another option") ||
                lower.contains("different option") ||
                lower.contains("suggest something else") ||
                lower.contains("something else") ||
                lower.contains("give me another") ||
                lower.contains("suggest another") ||
                lower.contains("new dish") ||
                lower.contains("give me a new") ||
                lower.contains("suggest a new")

        if (isNewProposalRequest) {
            return UserMessageIntentClass.NEW_READ_OR_PROPOSAL_REQUEST
        }

        val isFollowUpRead = (pendingMutation != null || hasActiveProposal) && isFollowUpQuestion(lower)
        if (isFollowUpRead) {
            return UserMessageIntentClass.FOLLOW_UP_TO_ACTIVE_PROPOSAL
        }

        val isProposalOrReadRequest = lower.contains("suggest") || lower.contains("recommend") || lower.contains("recipe") ||
                lower.contains("give me") || lower.contains("what can i cook") || lower.contains("what can i make") ||
                lower.contains("idea") || lower.contains("option") || lower.contains("haven't") || lower.contains("what's in my") ||
                lower.contains("what is in my") || lower.contains("show me") || lower.contains("what am i having") ||
                lower.contains("what dinner") || lower.contains("what lunch") || lower.contains("what breakfast")

        if (isProposalOrReadRequest) {
            return UserMessageIntentClass.NEW_READ_OR_PROPOSAL_REQUEST
        }

        val hasMutationVerb = lower.contains("add") || lower.contains("put") || lower.contains("save") ||
                lower.contains("schedule") || lower.contains("mark") || lower.contains("delete") ||
                lower.contains("remove") || lower.contains("clear") || lower.contains("regenerate")

        if (hasMutationVerb) {
            return UserMessageIntentClass.NEW_MUTATION_REQUEST
        }

        if (pendingMutation != null) {
            val isSlotAnswer = lower.contains("lunch") || lower.contains("dinner") || lower.contains("breakfast") ||
                    lower.contains("snack") || lower.contains("today") || lower.contains("tomorrow") ||
                    lower.contains("monday") || lower.contains("tuesday") || lower.contains("wednesday") ||
                    lower.contains("thursday") || lower.contains("friday") || lower.contains("saturday") || lower.contains("sunday") ||
                    runCatching { java.time.LocalDate.parse(lower) }.isSuccess

            if (isSlotAnswer) {
                return UserMessageIntentClass.ANSWER_TO_PENDING_CLARIFICATION
            }
        }

        return UserMessageIntentClass.AMBIGUOUS
    }

    private fun isFollowUpQuestion(text: String): Boolean {
        val lower = text.lowercase().trim()
        return lower.contains("how do i cook") || lower.contains("how do i make") ||
                lower.contains("how to cook") || lower.contains("how to make") || lower.contains("elaborate") ||
                lower.contains("tell me more") || lower.contains("explain") || lower.contains("can i use") ||
                lower.contains("is it") || lower.contains("make that") || lower.contains("change to") ||
                lower.contains("instead of") || lower.contains("serve ") || lower.contains("servings") ||
                lower.contains("substitute") || lower.contains("what about")
    }

    fun isAffirmativeConfirmation(text: String): Boolean {
        val lower = text.lowercase().trim()
        // "Yes but no cabbage" asks for a change, so it must not save the card as it stands.
        if (isNegativeConfirmation(lower) || asksForAChange.containsMatchIn(lower.replace('\u2019', '\''))) return false
        return lower == "yes" || lower == "yes please" || lower == "yeah" || lower == "yep" ||
                lower == "sure" || lower == "okay" || lower == "ok" || lower == "go ahead" ||
                lower == "do it" || lower == "please do" || lower == "add it" || lower == "add that" ||
                lower == "delete it" || lower == "delete" || lower == "confirm" || lower == "cook it" ||
                lower == "yes delete" || lower == "yes delete it" || lower == "yes do it" ||
                lower.startsWith("yes ") || lower.startsWith("yeah ") || lower.startsWith("yep ") ||
                lower.contains("confirm") || lower.contains("delete it")
    }

    private val asksForAChange = Regex("^no |don'?t|do not|\\bbut\\b|\\bno\\b|\\bwithout\\b|\\binstead\\b")

    /** The whole message is a refusal: "no", "cancel that", "don't save it". */
    private val plainRefusal = Regex(
        "(?:no )?(?:no|nope|no thanks|no thank you|not now|cancel|stop|never ?mind|" +
            "(?:do not|don'?t)(?: (?:save|add|do|bother with))?)" +
            "(?: (?:it|that|this|the meal|the recipe))?(?: thanks| thank you| please)?"
    )

    /**
     * A recipe card is only turned down by a plain refusal: "I don't want cabbage" or "no onions please" asks
     * for a different recipe. Anything else waiting (a delete, marking cooked) is dropped at any hint of no.
     */
    fun isNegativeConfirmation(text: String, pending: PendingAiMutation? = null): Boolean {
        val lower = text.lowercase().replace('\u2019', '\'').replace(Regex("[.,!]+"), " ").replace(Regex("\\s+"), " ").trim()
        if (plainRefusal.matches(lower)) return true
        if (pending == null || pending is PendingAiMutation.AddPlannedMeal) return false
        return lower.startsWith("no ") || lower.contains("don't") || lower.contains("dont") || lower.contains("do not")
    }
}
