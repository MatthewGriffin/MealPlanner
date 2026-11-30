package com.example.chatgpt_mealplanner.feature.shopping.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import com.example.chatgpt_mealplanner.core.model.StapleRuleMode
import com.example.chatgpt_mealplanner.core.util.StapleDraft
import com.example.chatgpt_mealplanner.core.util.StapleForm
import com.example.chatgpt_mealplanner.core.util.StapleSetup
import com.example.chatgpt_mealplanner.core.util.pickerLabel
import com.example.chatgpt_mealplanner.feature.inventory.ui.EnumDropdownSelector

/** Sets up or changes one staple rule. Nothing is saved until Save. */
@Composable
fun StapleRuleEditorDialog(
    draft: StapleDraft,
    onSave: (StapleForm) -> Unit,
    onDismiss: () -> Unit
) {
    var form by remember(draft.rule.id) { mutableStateOf(StapleSetup.formOf(draft.rule)) }
    val problem = StapleSetup.problem(form)
    val packs = form.mode == StapleRuleMode.PACK_COUNT
    // Only a rule typed by name can be renamed: the others are named after their pantry item.
    val nameCanChange = draft.itemId == null && draft.rule.canonicalIngredientId.startsWith(StapleSetup.BY_NAME)
    val numbers = KeyboardOptions(keyboardType = if (packs) KeyboardType.Number else KeyboardType.Decimal)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (nameCanChange) "Staple" else "Staple: ${form.name}") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (nameCanChange) {
                    OutlinedTextField(
                        value = form.name,
                        onValueChange = { form = form.copy(name = it) },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                EnumDropdownSelector(
                    label = "Keep track by",
                    options = StapleRuleMode.entries.toTypedArray(),
                    selectedOption = form.mode,
                    // Amounts of one kind make no sense as the other, so switching starts them again.
                    onOptionSelected = { if (it != form.mode) form = form.copy(mode = it, threshold = "", target = "") },
                    modifier = Modifier.fillMaxWidth(),
                    optionLabel = { if (it == StapleRuleMode.PACK_COUNT) "Number of packs" else "Amount" }
                )
                if (!packs) {
                    EnumDropdownSelector(
                        label = "Unit",
                        options = QuantityUnit.entries.toTypedArray(),
                        selectedOption = form.unit,
                        onOptionSelected = { form = form.copy(unit = it) },
                        modifier = Modifier.fillMaxWidth(),
                        optionLabel = { it.pickerLabel() }
                    )
                }
                OutlinedTextField(
                    value = form.threshold,
                    onValueChange = { form = form.copy(threshold = it) },
                    label = { Text(if (packs) "Buy when down to (packs)" else "Buy when down to") },
                    keyboardOptions = numbers,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = form.target,
                    onValueChange = { form = form.copy(target = it) },
                    label = { Text(if (packs) "Top up to (packs)" else "Top up to") },
                    keyboardOptions = numbers,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (problem != null) {
                    Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(form) }, enabled = problem == null) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
