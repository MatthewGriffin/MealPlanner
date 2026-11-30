package com.example.chatgpt_mealplanner.feature.shopping.ui

import androidx.compose.foundation.clickable
import androidx.compose.material3.Button
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.chatgpt_mealplanner.core.model.InventoryItem
import com.example.chatgpt_mealplanner.core.util.StapleSetup
import com.example.chatgpt_mealplanner.core.util.formatQuantityAndUnit
import com.example.chatgpt_mealplanner.feature.common.PickerOption
import com.example.chatgpt_mealplanner.feature.common.SearchPickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.chatgpt_mealplanner.core.model.StapleRule
import com.example.chatgpt_mealplanner.core.model.StapleRuleMode

@Composable
fun StapleRulesScreen(
    stapleRules: List<StapleRule>,
    onSaveRule: (StapleRule) -> Unit,
    onDeleteRule: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** On a follower the rules are the main phone's, so they are only shown. */
    readOnly: Boolean = false,
    pantryItems: List<InventoryItem> = emptyList(),
    onEditRule: (StapleRule) -> Unit = {},
    onAddForItem: (itemId: String) -> Unit = {},
    onAddByName: () -> Unit = {}
) {
    var adding by remember { mutableStateOf(false) }
    if (adding) {
        // Items that already have a rule switched on are edited from the list instead.
        val taken = stapleRules.filter { it.enabled }.map { it.canonicalIngredientId }.toSet()
        SearchPickerDialog(
            title = "Which item is a staple?",
            options = pantryItems.filter { StapleSetup.canonicalIdOf(it) !in taken }
                .sortedBy { it.displayName.lowercase() }
                .map { PickerOption(it.id, it.displayName, formatQuantityAndUnit(it.quantity, it.quantityUnit), it.canonicalName) },
            onPick = { adding = false; onAddForItem(it) },
            onDismiss = { adding = false },
            searchLabel = "Search your pantry",
            extraAction = "Not in my pantry" to { adding = false; onAddByName() }
        )
    }

    Column(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(modifier = Modifier.height(12.dp))
        if (readOnly) {
            Text(
                "Staple rules are set up on the main phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) { Text("Add staple") }
        }
        Spacer(modifier = Modifier.height(12.dp))
        if (stapleRules.isEmpty()) {
            Text(
                text = "No configured staple rules",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "A staple goes on the shopping list when what you have runs low.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(stapleRules, key = { it.id }) { rule ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !readOnly, onClickLabel = "Edit ${rule.displayName}") { onEditRule(rule) },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = rule.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = describeRule(rule),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (!readOnly) {
                                    Text("Tap to edit", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                            if (!readOnly) {
                                Switch(checked = rule.enabled, onCheckedChange = { onSaveRule(rule.copy(enabled = it)) })
                                IconButton(onClick = { onDeleteRule(rule.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete Rule")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun describeRule(rule: StapleRule): String {
    val form = StapleSetup.formOf(rule)
    return if (rule.mode == StapleRuleMode.PACK_COUNT) {
        "Buy when down to ${form.threshold} ${if (form.threshold == "1") "pack" else "packs"} or fewer, up to ${form.target}"
    } else {
        "Buy when down to ${formatQuantityAndUnit(rule.thresholdQuantity ?: 0.0, rule.thresholdUnit)} or less, up to ${formatQuantityAndUnit(rule.targetQuantity ?: 0.0, rule.targetUnit)}"
    }
}
