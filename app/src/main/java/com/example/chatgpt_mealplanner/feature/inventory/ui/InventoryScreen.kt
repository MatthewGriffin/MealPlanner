package com.example.chatgpt_mealplanner.feature.inventory.ui

import androidx.compose.material3.LoadingIndicator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import com.example.chatgpt_mealplanner.core.model.FoodCategory
import com.example.chatgpt_mealplanner.core.model.InventoryItem
import com.example.chatgpt_mealplanner.core.model.ItemStatus
import com.example.chatgpt_mealplanner.core.model.QuantityConfidence
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import com.example.chatgpt_mealplanner.core.model.StorageLocation
import com.example.chatgpt_mealplanner.feature.inventory.InventoryFilter
import com.example.chatgpt_mealplanner.feature.inventory.InventoryUiEvent
import com.example.chatgpt_mealplanner.feature.inventory.InventoryUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InventoryScreen(
    state: InventoryUiState,
    onEvent: (InventoryUiEvent) -> Unit,
    onScanBarcodeClicked: () -> Unit = {},
    onSearchProducts: (suspend (String) -> List<com.example.chatgpt_mealplanner.core.barcode.BarcodeLookupResult>)? = null,
    modifier: Modifier = Modifier,
    onAddLowStockToShopping: ((InventoryItem) -> Unit)? = null,
    onOpenAssistant: (kitName: String) -> Unit = {},
    usage: com.example.chatgpt_mealplanner.core.quota.UsageSnapshot = com.example.chatgpt_mealplanner.core.quota.UsageSnapshot(unlimited = true),
    onOpenPlans: (() -> Unit)? = null,
    /** Opens the staple editor for an item being marked. Null (a follower) marks it straight away. */
    onSetUpStaple: ((itemId: String) -> Unit)? = null
) {
    LaunchedEffect(state.stapleSetupItemId) {
        state.stapleSetupItemId?.let { id ->
            onEvent(InventoryUiEvent.StapleSetupOpened)
            onSetUpStaple?.invoke(id)
        }
    }
    var kitPromptName by remember { mutableStateOf<String?>(null) }
    var viewKit by remember { mutableStateOf<Pair<InventoryItem, com.example.chatgpt_mealplanner.core.database.entity.KitInstructionEntity>?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    var showAddDialog by remember { mutableStateOf(false) }
    var correctionItem by remember { mutableStateOf<InventoryItem?>(null) }
    var deleteItemTarget by remember { mutableStateOf<InventoryItem?>(null) }
    var mergeSourceItem by remember { mutableStateOf<InventoryItem?>(null) }
    var showFilterMenu by remember { mutableStateOf(false) }

    LaunchedEffect(state.userMessage) {
        state.userMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            onEvent(InventoryUiEvent.ClearMessage)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            // Search field
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = { onEvent(InventoryUiEvent.SearchQueryChanged(it)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                placeholder = { Text("Search pantry items...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true
            )

            // Keep the filter and quick actions above the list so they never cover item controls.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    OutlinedButton(
                        onClick = { showFilterMenu = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(state.activeFilter.displayName, modifier = Modifier.weight(1f))
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = null)
                    }
                    DropdownMenu(
                        expanded = showFilterMenu,
                        onDismissRequest = { showFilterMenu = false }
                    ) {
                        InventoryFilter.entries.forEach { filter ->
                            DropdownMenuItem(
                                text = { Text(filter.displayName) },
                                onClick = {
                                    showFilterMenu = false
                                    onEvent(InventoryUiEvent.SelectFilter(filter))
                                }
                            )
                        }
                    }
                }
                var showAddMenu by remember { mutableStateOf(false) }
                Box {
                    Button(onClick = { showAddMenu = true }, modifier = Modifier.testTag("inventory-add-menu")) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Add")
                    }
                    DropdownMenu(expanded = showAddMenu, onDismissRequest = { showAddMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Scan a barcode") },
                            leadingIcon = { Icon(Icons.Default.QrCodeScanner, contentDescription = null) },
                            onClick = { showAddMenu = false; onScanBarcodeClicked() }
                        )
                        DropdownMenuItem(
                            text = { Text("Add many from a list") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null) },
                            onClick = { showAddMenu = false; onEvent(InventoryUiEvent.OpenBulkAdd) }
                        )
                        DropdownMenuItem(
                            text = { Text("Add one item") },
                            leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                            onClick = { showAddMenu = false; showAddDialog = true }
                        )
                    }
                }
            }

            if (state.isFollowerPaired && state.followerSyncStatus != null) {
                FollowerSyncStatusCard(
                    status = state.followerSyncStatus,
                    onSyncNowClicked = { onEvent(InventoryUiEvent.TriggerManualSync) }
                )
            }

            if (state.isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LoadingIndicator()
                }
            } else if (state.filteredItems.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No inventory items found.", style = MaterialTheme.typography.bodyLarge)
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(state.filteredItems, key = { it.id }) { item ->
                        InventoryItemCard(
                            item = item,
                            needsInstructions = item.id in state.kitsWithoutInstructions,
                            onScanPacket = { onOpenAssistant(item.displayName) },
                            onViewInstructions = state.kitInstructionsByItem[item.id]?.let { saved -> { viewKit = item to saved } },
                            onItemClick = { onEvent(InventoryUiEvent.SelectItemForEdit(item)) },
                            onToggleStaple = {
                                if (!item.staple && onSetUpStaple != null) onSetUpStaple(item.id)
                                else onEvent(InventoryUiEvent.ToggleStaple(item.id))
                            },
                            onMarkAsOut = { onEvent(InventoryUiEvent.MarkAsOut(item.id)) },
                            onCorrection = { correctionItem = item },
                            onMergeRequested = { mergeSourceItem = item },
                            onDeleteRequested = { deleteItemTarget = item },
                            onAddToShoppingList = if (item.status == ItemStatus.LOW && onAddLowStockToShopping != null) {
                                { onAddLowStockToShopping(item) }
                            } else null
                        )
                    }
                }
            }
        }
    }

    state.bulkAdd?.let { BulkAddDialog(state = it, onEvent = onEvent, usage = usage, onOpenPlans = onOpenPlans) }

    if (showAddDialog) {
        AddEditItemDialog(
            item = null,
            onDismiss = { showAddDialog = false },
            onSave = { newItem ->
                // A new staple is saved unmarked: it is marked when its rule is saved in the editor.
                val setUp = newItem.staple && onSetUpStaple != null
                onEvent(InventoryUiEvent.AddItemRequested(if (setUp) newItem.copy(staple = false) else newItem, setUp))
                if (newItem.category == FoodCategory.KITS_MIXES) kitPromptName = newItem.displayName
                showAddDialog = false
            },
            onSearchProducts = onSearchProducts
        )
    }

    state.selectedItemForEdit?.let { itemToEdit ->
        AddEditItemDialog(
            item = itemToEdit,
            onDismiss = { onEvent(InventoryUiEvent.SelectItemForEdit(null)) },
            onSave = { updatedItem ->
                val wasStaple = state.rawItems.firstOrNull { it.id == updatedItem.id }?.staple == true
                val setUp = updatedItem.staple && !wasStaple && onSetUpStaple != null
                onEvent(InventoryUiEvent.UpdateItemRequested(if (setUp) updatedItem.copy(staple = false) else updatedItem, setUp))
                if (updatedItem.category == FoodCategory.KITS_MIXES && itemToEdit.category != FoodCategory.KITS_MIXES) {
                    kitPromptName = updatedItem.displayName
                }
            },
            onSearchProducts = onSearchProducts
        )
    }

    viewKit?.let { (item, saved) ->
        val sourceText = when (saved.source) {
            "PHOTO_TEXT" -> "read from a photo by the phone"
            "PHOTO_IMAGE" -> "read from a photo by Claude"
            "WEB" -> "found online" + (saved.sourceNote?.let { " ($it)" } ?: "")
            "USER" -> "typed by you"
            else -> saved.source
        }
        AlertDialog(
            onDismissRequest = { viewKit = null },
            title = { Text(saved.displayName) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Saved ${sourceText}.", style = MaterialTheme.typography.labelMedium)
                    Text(saved.instructions, style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = { TextButton(onClick = { viewKit = null }) { Text("Close") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { viewKit = null; onOpenAssistant(item.displayName) }) { Text("Scan again") }
                    TextButton(onClick = { onEvent(InventoryUiEvent.DeleteKitInstructions(saved.normalizedName)); viewKit = null }) { Text("Forget") }
                }
            }
        )
    }

    kitPromptName?.let { kit ->
        AlertDialog(
            onDismissRequest = { kitPromptName = null },
            title = { Text("Scan the packet now?") },
            text = { Text("\"$kit\" is a kit. Claude needs its packet instructions to cook with it. If you haven't saved them yet, scan it now.") },
            confirmButton = {
                TextButton(onClick = { kitPromptName = null; onOpenAssistant(kit) }, modifier = Modifier.testTag("kit-scan-now")) { Text("Scan packet") }
            },
            dismissButton = { TextButton(onClick = { kitPromptName = null }) { Text("Later") } }
        )
    }

    deleteItemTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteItemTarget = null },
            title = { Text("Delete \"${item.displayName}\"?") },
            text = { Text("This will remove \"${item.displayName}\" from your active inventory while preserving transaction history.") },
            confirmButton = {
                Button(
                    onClick = {
                        onEvent(InventoryUiEvent.DiscardItem(item.id, "User requested deletion"))
                        deleteItemTarget = null
                    }
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteItemTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    mergeSourceItem?.let { source ->
        MergeItemsDialog(
            sourceItem = source,
            availableItems = state.rawItems.filter { it.id != source.id && it.status != ItemStatus.DISCARDED },
            onDismiss = { mergeSourceItem = null },
            onConfirmMerge = { survivorId, mergedId, preferredName ->
                onEvent(InventoryUiEvent.MergeRequested(survivorId, mergedId, preferredName))
                mergeSourceItem = null
            }
        )
    }

    correctionItem?.let { item ->
        CorrectionDialog(
            item = item,
            onDismiss = { correctionItem = null },
            onConfirm = { newQty, newUnit, confidence, note ->
                onEvent(InventoryUiEvent.RecordCorrection(item.id, newQty, newUnit, confidence, note = note))
                correctionItem = null
            }
        )
    }
}

@Composable
fun StatusChip(status: ItemStatus) {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    // Brighter shades on dark backgrounds so the label stays readable.
    val (color, text) = when (status) {
        ItemStatus.AVAILABLE -> (if (dark) Color(0xFF8FD099) else Color(0xFF1F6B2B)) to "Available"
        ItemStatus.LOW -> (if (dark) Color(0xFFFFB074) else Color(0xFFB84200)) to "Low Stock"
        ItemStatus.USE_SOON -> (if (dark) Color(0xFFFF9A8F) else Color(0xFFB3261E)) to "Use Soon"
        ItemStatus.OUT -> (if (dark) Color(0xFFC4C9C0) else Color(0xFF5F625C)) to "Out of Stock"
        ItemStatus.DISCARDED -> (if (dark) Color(0xFFA9AEA5) else Color(0xFF777A74)) to "Discarded"
        ItemStatus.NEEDS_CONFIRMATION -> (if (dark) Color(0xFF9CC9FF) else Color(0xFF1760B0)) to "Needs Review"
    }
    Surface(
        color = color.copy(alpha = 0.15f),
        shape = RoundedCornerShape(12.dp)
    ) {
        Text(
            text = text,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun InventoryItemCard(
    item: InventoryItem,
    needsInstructions: Boolean = false,
    onScanPacket: () -> Unit = {},
    onViewInstructions: (() -> Unit)? = null,
    onItemClick: () -> Unit,
    onToggleStaple: () -> Unit,
    onMarkAsOut: () -> Unit,
    onCorrection: () -> Unit,
    onMergeRequested: () -> Unit,
    onDeleteRequested: () -> Unit,
    onAddToShoppingList: (() -> Unit)? = null
) {
    var showMenu by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onItemClick),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            if (needsInstructions) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Row(modifier = Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "No packet instructions yet",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f).testTag("kit-no-instructions")
                        )
                        FilledTonalButton(onClick = onScanPacket, modifier = Modifier.testTag("kit-scan-packet")) { Text("Scan packet") }
                    }
                }
            }
            if (onViewInstructions != null) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Row(modifier = Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Packet instructions saved",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onViewInstructions, modifier = Modifier.testTag("kit-view-instructions")) { Text("View") }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onToggleStaple) {
                        Icon(
                            imageVector = if (item.staple) Icons.Default.Star else Icons.Default.StarOutline,
                            contentDescription = if (item.staple) "Remove from Staples" else "Mark as Staple",
                            tint = if (item.staple) Color(0xFFFFB300) else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    StatusChip(status = item.status)

                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Item Options")
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Edit Item") },
                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    onItemClick()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Correct quantity") },
                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    onCorrection()
                                }
                            )
                            if (item.status != ItemStatus.OUT) {
                                DropdownMenuItem(
                                    text = { Text("Mark as out") },
                                    leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        onMarkAsOut()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Merge with another item") },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.MergeType, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    onMergeRequested()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Delete Item") },
                                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    onDeleteRequested()
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            val qtyText = when (item.quantityConfidence) {
                QuantityConfidence.EXACT -> com.example.chatgpt_mealplanner.core.util.describeAmount(item.quantity ?: 0.0, item.quantityUnit)
                QuantityConfidence.APPROXIMATE -> "About " + com.example.chatgpt_mealplanner.core.util.describeAmount(item.quantity ?: 0.0, item.quantityUnit)
                QuantityConfidence.UNKNOWN -> "Unknown quantity"
            }
            Text(
                text = qtyText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (onAddToShoppingList != null) {
                Spacer(modifier = Modifier.height(4.dp))
                FilledTonalButton(onClick = onAddToShoppingList, modifier = Modifier.fillMaxWidth()) {
                    Text("Add to shopping list")
                }
            }
        }
    }
}

@Composable
fun AddEditItemDialog(
    item: InventoryItem?,
    onDismiss: () -> Unit,
    onSave: (InventoryItem) -> Unit,
    onSearchProducts: (suspend (String) -> List<com.example.chatgpt_mealplanner.core.barcode.BarcodeLookupResult>)? = null
) {
    var formState by remember { mutableStateOf(AddEditItemFormState.fromInventoryItem(item)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (item == null) "Add Inventory Item" else "Edit Inventory Item") },
        text = {
            AddEditItemForm(
                formState = formState,
                onFormStateChange = { formState = it },
                onSearchProducts = onSearchProducts
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    if (formState.displayName.isBlank()) return@Button
                    val updated = formState.toInventoryItem()
                    onSave(updated)
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun CorrectionDialog(
    item: InventoryItem,
    onDismiss: () -> Unit,
    onConfirm: (Double, QuantityUnit, QuantityConfidence, String?) -> Unit
) {
    var qtyText by remember { mutableStateOf(item.quantity?.toString() ?: "1.0") }
    var selectedUnit by remember { mutableStateOf(item.quantityUnit ?: QuantityUnit.UNIT) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Correct Quantity & Unit") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Item: ${item.displayName}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = qtyText,
                    onValueChange = { qtyText = it },
                    label = { Text("New Quantity") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                EnumDropdownSelector(
                    label = "Unit",
                    options = QuantityUnit.entries.toTypedArray(),
                    selectedOption = selectedUnit,
                    onOptionSelected = { selectedUnit = it },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val qty = qtyText.toDoubleOrNull() ?: (item.quantity ?: 1.0)
                    onConfirm(qty, selectedUnit, QuantityConfidence.EXACT, "User correction")
                }
            ) {
                Text("Confirm")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun MergeItemsDialog(
    sourceItem: InventoryItem,
    availableItems: List<InventoryItem>,
    onDismiss: () -> Unit,
    onConfirmMerge: (survivorId: String, mergedId: String, preferredName: String) -> Unit
) {
    var selectedTargetItem by remember { mutableStateOf<InventoryItem?>(null) }

    var preferredNameOption by remember { mutableStateOf(sourceItem.displayName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Merge Inventory Items") },
        text = {
            Column {
                Text(
                    text = "Select an item to merge with \"${sourceItem.displayName}\":",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(8.dp))
                fun described(item: InventoryItem) =
                    com.example.chatgpt_mealplanner.core.util.formatQuantityAndUnit(item.quantity, item.quantityUnit)
                com.example.chatgpt_mealplanner.feature.common.SearchableSelectField(
                    label = "Merge with",
                    selectedText = selectedTargetItem?.let { item -> described(item).let { if (it.isEmpty()) item.displayName else "${item.displayName} ($it)" } } ?: "Choose an item",
                    options = availableItems.sortedBy { it.displayName.lowercase() }.map {
                        com.example.chatgpt_mealplanner.feature.common.PickerOption(it, it.displayName, described(it), it.canonicalName)
                    },
                    onPick = {
                        selectedTargetItem = it
                        preferredNameOption = sourceItem.displayName
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                selectedTargetItem?.let { target ->
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Merge Preview:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    EnumDropdownSelector(
                        label = "Resulting Display Name",
                        options = arrayOf(sourceItem.displayName, target.displayName),
                        selectedOption = preferredNameOption,
                        onOptionSelected = { preferredNameOption = it },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    val combinedQty = (sourceItem.quantity ?: 0.0) + (target.quantity ?: 0.0)
                    Text("Resulting Combined Quantity: $combinedQty ${sourceItem.quantityUnit?.name ?: target.quantityUnit?.name ?: ""}")
                    Text("Resulting Staple State: ${if (sourceItem.staple || target.staple) "Staple" else "Not Staple"}")
                }
            }
        },
        confirmButton = {
            if (selectedTargetItem != null) {
                Button(
                    onClick = {
                        val survivorId = if (preferredNameOption == sourceItem.displayName) sourceItem.id else selectedTargetItem!!.id
                        val mergedId = if (survivorId == sourceItem.id) selectedTargetItem!!.id else sourceItem.id
                        onConfirmMerge(survivorId, mergedId, preferredNameOption)
                    }
                ) {
                    Text("Confirm Merge")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun FollowerSyncStatusCard(
    status: com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncStatusModel,
    onSyncNowClicked: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(
            containerColor = when (status.state) {
                com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.ACCESS_REVOKED -> MaterialTheme.colorScheme.errorContainer
                com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.SYNC_ERROR -> MaterialTheme.colorScheme.errorContainer
                com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.PENDING_CHANGES -> MaterialTheme.colorScheme.secondaryContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val title = when (status.state) {
                    com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.UNPAIRED -> "Pairing required"
                    com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.BOOTSTRAP_REQUIRED -> "Initial snapshot required"
                    com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.ACCESS_REVOKED -> "Access revoked by Main"
                    com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.AUTHENTICATION_REQUIRED -> "Authentication required"
                    com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.SYNC_ERROR -> "Sync couldn't connect to Main"
                    com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.SYNCING -> "Syncing with Main..."
                    com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.PENDING_CHANGES -> "${status.pendingUploadCount} change(s) waiting to upload"
                    com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.NO_PENDING_UPLOADS -> "No changes waiting to upload"
                }

                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (status.state != com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.SYNCING &&
                        status.state != com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.ACCESS_REVOKED &&
                        status.state != com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.UNPAIRED
                    ) {
                        TextButton(onClick = onSyncNowClicked) {
                            Text(if (status.state == com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.BOOTSTRAP_REQUIRED) "Retry Bootstrap" else "Sync Now")
                        }
                    }

                    TextButton(onClick = { isExpanded = !isExpanded }) {
                        Text(if (isExpanded) "Hide Details" else "Details")
                    }
                }
            }

            if (status.state == com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.SYNCING) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
            if (status.state != com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.ACCESS_REVOKED && status.state != com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.UNPAIRED) {
                // Re-read the clock every 15 seconds so "x min ago" keeps counting up on its own.
                var now by remember { mutableStateOf(System.currentTimeMillis()) }
                LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(15_000); now = System.currentTimeMillis() } }
                val last = status.lastSyncTime
                Text(
                    text = when {
                        status.state == com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.SYNCING -> "Checking with Main\u2026"
                        last == null -> "Not synced with Main yet"
                        now - last < 15_000 -> "Synced just now"
                        else -> "Last synced " + android.text.format.DateUtils.getRelativeTimeSpanString(last, now, android.text.format.DateUtils.MINUTE_IN_MILLIS)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (status.state == com.example.chatgpt_mealplanner.core.sync.follower.repository.FollowerSyncState.ACCESS_REVOKED) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Access was revoked by the Main device. Your local inventory remains on this device, but it can no longer sync. Open Household to reconnect with a re-authorise code, or to use this phone on its own.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }

            if (isExpanded) {
                Spacer(modifier = Modifier.height(8.dp))

                if (status.lastSyncTime != null) {
                    val sdf = SimpleDateFormat("MMM dd, yyyy HH:mm:ss", Locale.US)
                    Text(
                        text = "Last successful refresh from Main: ${sdf.format(Date(status.lastSyncTime))}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold
                    )
                } else {
                    Text(
                        text = "Last successful refresh from Main: None yet",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                Text("Changes not yet confirmed by Main: ${status.pendingUploadCount}", style = MaterialTheme.typography.bodySmall)
                if (status.conflictCount > 0) {
                    Text("Conflicts needing review on Main: ${status.conflictCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                }
                if (status.pendingApprovalCount > 0) {
                    Text("Approvals waiting for Main: ${status.pendingApprovalCount}", style = MaterialTheme.typography.bodySmall)
                }
                if (status.rejectedCount > 0) {
                    Text("Rejected operations: ${status.rejectedCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }

                status.mainAddress?.let { address ->
                    Text("Main phone address: $address", style = MaterialTheme.typography.bodySmall)
                }
                status.lastAttemptAt?.let { at ->
                    Text(
                        "Last sync attempt: ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(at))} \u2013 ${if (status.lastAttemptOk == true) "worked" else "didn't complete"}",
                        style = MaterialTheme.typography.bodySmall
                    )
                } ?: Text("No sync attempt yet since the app started", style = MaterialTheme.typography.bodySmall)
                status.lastError?.let { error ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Last problem: $error", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }

                if (status.canonicalCursor != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Diagnostics: Reconciled Canonical Sequence ${status.canonicalCursor}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            }
        }
    }
}
