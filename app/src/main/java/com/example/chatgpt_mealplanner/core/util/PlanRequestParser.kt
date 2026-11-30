package com.example.chatgpt_mealplanner.core.util

import com.example.chatgpt_mealplanner.core.model.MealType
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** One meal of a multi-meal plan the user asked for. */
data class PlanSlot(val date: LocalDate, val mealType: MealType)

/**
 * Works out which meals a plan request covers, so the app (not Claude) can count them and ask
 * for them one at a time. Returns null when the message is not a request for two or more meals.
 *
 * "plan 3 dinners" = three dinners from today; "meal plan for next week" = dinners Monday to
 * Sunday of next week; "plan breakfast and dinner for this weekend" = those meals on Saturday and Sunday.
 */
object PlanRequestParser {
    private const val MAX_SLOTS = 21
    private val NUMBER_WORDS = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7)
    private val COUNT = Regex("\\b(\\d+|one|two|three|four|five|six|seven)\\s+(breakfasts?|lunch(?:es)?|dinners?|suppers?|meals?|days?)\\b")
    private val MEAL_WORDS = listOf(
        MealType.BREAKFAST to Regex("\\bbreakfasts?\\b"),
        MealType.LUNCH to Regex("\\blunch(?:es)?\\b"),
        MealType.DINNER to Regex("\\b(dinners?|suppers?)\\b")
    )
    private val ALL_MEALS = Regex("\\b(all (my |the )?meals|every meal|meals a day|meals per day|three meals)\\b")

    /** "weekly", "a week's plan", "a weeks plan", "my whole week": all mean seven days. "Last week" and "the weekly shop" don't. */
    private val A_WEEK = Regex("\\b(weekly(?! (food )?shop)|week['\u2019]?s(?! (food )?shop)|(a|my|our|the|whole|full|entire)( whole| full| entire)? week(?!ly| ?(food )?shop)|week of|(7|seven)[ -]days?)\\b")
    private val MEALS_FOR_A_WEEK = Regex("\\b(make|give|do|sort|suggest|create|need|want)\\b.*\\b(breakfasts|lunches|dinners|meals) for (the|this|next|a) (whole )?week\\b")
    private val MEALS_OR_WEEK_OF = Regex("\\b(breakfasts|lunches|dinners|suppers|meals|week of|weeks? worth|week['\u2019]s worth)\\b")
    /** Looking at or clearing a plan that already exists isn't asking for a new one. */
    private val ABOUT_A_PLAN = Regex(
        "\\b(show( me)?|open|delete|remove|clear|cancel|what['\u2019]?s (on|in)|what is (on|in)|what (did|do) (we|i)|when (is|are|did))\\b[^.?!]*\\bplan(ner)?\\b"
    )
    private val ONE_DAY = Regex("\\b(tonight|today|tomorrow)")
    private val SEVERAL_DAYS = Regex("\\b(next week|this week|rest of the week|for (a|the|the whole|the next) week|week of|weekend)\\b")

    fun parse(message: String, today: LocalDate = LocalDate.now()): List<PlanSlot>? {
        val text = message.lowercase()
        if (ABOUT_A_PLAN.containsMatchIn(text)) return null
        // "Add milk to the weekly plan" adds a thing; "add a week of dinners to my plan" asks for meals.
        if (text.trimStart().startsWith("add ") && !MEALS_OR_WEEK_OF.containsMatchIn(text)) return null
        if (!Regex("\\b(plan|meal ?plan)\\b").containsMatchIn(text) && !MEALS_FOR_A_WEEK.containsMatchIn(text)) return null

        val count = COUNT.find(text)
        val countNumber = count?.let { it.groupValues[1].toIntOrNull() ?: NUMBER_WORDS[it.groupValues[1]] }
        val countIsDays = count?.groupValues?.get(2)?.startsWith("day") == true

        val types = when {
            ALL_MEALS.containsMatchIn(text) -> listOf(MealType.BREAKFAST, MealType.LUNCH, MealType.DINNER)
            else -> MEAL_WORDS.filter { it.second.containsMatchIn(text) }.map { it.first }.ifEmpty { listOf(MealType.DINNER) }
        }

        // One named day ("plan tonight's dinner") is a single meal, whatever else is mentioned.
        if (countNumber == null && ONE_DAY.containsMatchIn(text) && !SEVERAL_DAYS.containsMatchIn(text)) return null

        val days: List<LocalDate> = when {
            "next week" in text -> daysFrom(today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)), 7)
            "this week" in text || "rest of the week" in text ->
                daysFrom(today, 8 - today.dayOfWeek.value)
            "weekend" in text -> daysFrom(today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)), 2)
            countIsDays && countNumber != null -> daysFrom(today, countNumber)
            countNumber == null && A_WEEK.containsMatchIn(text) -> daysFrom(today, 7)
            countNumber != null -> daysFrom(today, countNumber)
            else -> return null
        }

        val all = days.flatMap { day -> types.map { PlanSlot(day, it) } }
        val slots = if (countNumber != null && !countIsDays) all.take(countNumber) else all
        return slots.take(MAX_SLOTS).takeIf { it.size >= 2 }
    }

    private fun daysFrom(start: LocalDate, count: Int): List<LocalDate> =
        (0 until count.coerceIn(0, 14)).map { start.plusDays(it.toLong()) }
}
