package com.example.chatgpt_mealplanner.feature.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Surface
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** One thing that can be picked. [searchText] is anything else the search should find it by. */
data class PickerOption<T>(val value: T, val title: String, val detail: String? = null, val searchText: String = "")

/** The options holding every word typed, in any order, keeping the order they were given in. */
fun <T> searchOptions(options: List<PickerOption<T>>, query: String): List<PickerOption<T>> {
    val words = query.lowercase().split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return options
    return options.filter { option ->
        val text = "${option.title} ${option.searchText}".lowercase()
        words.all { it in text }
    }
}

/**
 * A search box over a long list: type a few letters and tap the one wanted. Used wherever an item is picked from the
 * pantry or the shopping list, which are too long to scroll through as a plain menu. [extraAction] is a choice that
 * isn't one of the items, such as leaving a line unlinked. It fills the screen and shrinks above the keyboard, so the
 * keyboard never covers the last results or the buttons.
 */
@Composable
fun <T> SearchPickerDialog(
    title: String,
    options: List<PickerOption<T>>,
    onPick: (T) -> Unit,
    onDismiss: () -> Unit,
    searchLabel: String = "Search",
    extraAction: Pair<String, () -> Unit>? = null
) {
    var query by remember { mutableStateOf("") }
    val shown = remember(options, query) { searchOptions(options, query) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(searchLabel) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (shown.isEmpty()) {
                    Text("Nothing matches.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                } else {
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(shown) { option ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(option.value) }
                                    .padding(vertical = 10.dp)
                            ) {
                                Text(option.title, style = MaterialTheme.typography.bodyLarge)
                                option.detail?.takeIf { it.isNotEmpty() }?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    extraAction?.let { (label, action) -> TextButton(onClick = action) { Text(label) } }
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
            }
        }
    }
}

/** Looks like a dropdown, and opens a [SearchPickerDialog] instead of one long menu. */
@Composable
fun <T> SearchableSelectField(
    label: String,
    selectedText: String,
    options: List<PickerOption<T>>,
    onPick: (T) -> Unit,
    modifier: Modifier = Modifier,
    dialogTitle: String = label
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        OutlinedTextField(
            value = selectedText,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null) },
            modifier = Modifier.fillMaxWidth()
        )
        // The text field would take the tap for itself, so this sits over it.
        Box(Modifier.matchParentSize().clickable(onClickLabel = dialogTitle) { open = true })
    }
    if (open) {
        SearchPickerDialog(title = dialogTitle, options = options, onPick = { onPick(it); open = false }, onDismiss = { open = false })
    }
}
