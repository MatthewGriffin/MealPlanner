package com.example.chatgpt_mealplanner.feature.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.example.chatgpt_mealplanner.core.model.InventoryItem
import com.example.chatgpt_mealplanner.core.util.formatQuantityAndUnit

/** A search box over the pantry: type a few letters and tap the item that is the same thing. */
@Composable
fun PantryItemPickerDialog(
    title: String,
    items: List<InventoryItem>,
    onPick: (InventoryItem) -> Unit,
    onDismiss: () -> Unit
) {
    val options = remember(items) {
        items.sortedBy { it.displayName.lowercase() }.map { item ->
            PickerOption(item, item.displayName, item.quantity?.let { formatQuantityAndUnit(it, item.quantityUnit) }, item.canonicalName)
        }
    }
    SearchPickerDialog(title = title, options = options, onPick = onPick, onDismiss = onDismiss, searchLabel = "Search your pantry")
}
