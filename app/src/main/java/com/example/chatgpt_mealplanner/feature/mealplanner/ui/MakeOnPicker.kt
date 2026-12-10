package com.example.chatgpt_mealplanner.feature.mealplanner.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.chatgpt_mealplanner.core.model.Meal
import com.example.chatgpt_mealplanner.core.model.MealStatus
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.chatgpt_mealplanner.core.util.MealParts
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal fun shortDate(date: String): String = runCatching {
    LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))
}.getOrDefault(date)

/** Which day a part of a meal is made: the meal's day or up to a few days before, never in the past. */
@Composable
internal fun MakeOnPicker(mealDate: String, daysAhead: Int, onPicked: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val untilMeal = runCatching { ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(mealDate)).toInt() }.getOrDefault(0)
    val most = untilMeal.coerceIn(0, MealParts.MOST_DAYS_AHEAD)
    fun label(days: Int) = shortDate(MealParts.dateFor(mealDate, days)) + when (days) {
        0 -> " (same day as the meal)"
        1 -> " (1 day before)"
        else -> " ($days days before)"
    }
    Box {
        TextButton(onClick = { open = true }) { Text("Make on: ${label(daysAhead.coerceIn(0, most))} \u25BE") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            (0..most).forEach { days ->
                DropdownMenuItem(text = { Text(label(days)) }, onClick = { open = false; onPicked(days) })
            }
        }
    }
}

/** One part in its meal's list: whether it is cooked, its name and the day it is made. */
@Composable
internal fun MealPartRow(part: Meal, onClick: () -> Unit) {
    val mark = if (part.status == MealStatus.COOKED) "\u2713" else "\u25CB"
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp)) {
        Text("$mark ${part.title}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(shortDate(part.date), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
}
