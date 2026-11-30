package com.example.chatgpt_mealplanner.feature.shopping.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.chatgpt_mealplanner.core.shopping.ShopMap
import com.example.chatgpt_mealplanner.core.shopping.ShopPoint
import com.example.chatgpt_mealplanner.feature.shopping.ShopChoice

/** What the app has learned about a shop: a sketch of where items were ticked, and the items by spot. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShopMapDialog(
    shops: List<ShopChoice>,
    selectedShopId: String,
    map: ShopMap?,
    onSelectShop: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Shop map", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Close") }
                }
                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
                    OutlinedTextField(
                        value = shops.firstOrNull { it.id == selectedShopId }?.name.orEmpty(),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Shop") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    )
                    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        shops.forEach { shop ->
                            DropdownMenuItem(text = { Text(shop.name) }, onClick = { onSelectShop(shop.id); expanded = false })
                        }
                    }
                }
                Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Spacer(Modifier.height(8.dp))
                    if (map == null) {
                        Text("Loading\u2026")
                    } else if (map.spots.isEmpty() && map.unplaced.isEmpty()) {
                        Text("Nothing is recorded for this shop yet. Tap Start shopping, tick items off as you pick them up, then tap Finish.")
                    } else {
                        if (map.spots.isNotEmpty()) {
                            Text(
                                "A rough sketch from your step counter and compass, with north at the top. It isn't a floor plan, and it gets better with more trips. S is where you tapped Start shopping; the numbers are a suggested walk.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            ShopSketch(map)
                            Spacer(Modifier.height(8.dp))
                            map.spots.forEach { spot ->
                                Text("${spot.number}. ${spot.items.joinToString()}", style = MaterialTheme.typography.bodyMedium)
                            }
                        } else {
                            Text(
                                "No positions are recorded for this shop. To draw a map, tick \"Also learn the shop's layout\" when you start shopping, allow Physical activity, and keep the app open as you walk.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        if (map.unplaced.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                if (map.spots.isEmpty()) "The order you find things in" else "Not on the sketch yet, in the order you find them",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            map.unplaced.forEach { Text("\u2022 $it", style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShopSketch(map: ShopMap) {
    val measurer = rememberTextMeasurer()
    val line = MaterialTheme.colorScheme.outline
    val spotColour = MaterialTheme.colorScheme.primary
    val startColour = MaterialTheme.colorScheme.tertiary
    val onSpot = MaterialTheme.colorScheme.onPrimary
    val onStart = MaterialTheme.colorScheme.onTertiary
    Canvas(
        modifier = Modifier.fillMaxWidth().aspectRatio(1f)
            .semantics { contentDescription = "Sketch of ${map.spots.size} places in the shop, listed below" }
    ) {
        val points = map.spots.map { it.point } + ShopPoint(0.0, 0.0)
        val minX = points.minOf { it.x }
        val maxX = points.maxOf { it.x }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        val margin = 20.dp.toPx()
        // One scale both ways, so distances look right; a very small walk isn't blown up to fill the screen.
        val span = maxOf(maxX - minX, maxY - minY, 10.0)
        val scale = (size.minDimension - 2 * margin) / span.toFloat()
        fun place(p: ShopPoint) = Offset(
            size.width / 2 + ((p.x - (minX + maxX) / 2) * scale).toFloat(),
            size.height / 2 - ((p.y - (minY + maxY) / 2) * scale).toFloat()
        )
        drawRect(color = line, style = Stroke(width = 1.dp.toPx()))
        val walk = listOf(ShopPoint(0.0, 0.0)) + map.spots.map { it.point }
        walk.zipWithNext().forEach { (a, b) -> drawLine(line, place(a), place(b), strokeWidth = 1.5.dp.toPx()) }
        fun marker(at: Offset, label: String, fill: androidx.compose.ui.graphics.Color, ink: androidx.compose.ui.graphics.Color) {
            drawCircle(fill, radius = 11.dp.toPx(), center = at)
            val text = measurer.measure(label, TextStyle(color = ink, fontSize = 11.sp, fontWeight = FontWeight.Bold))
            drawText(text, topLeft = Offset(at.x - text.size.width / 2, at.y - text.size.height / 2))
        }
        map.spots.forEach { marker(place(it.point), it.number.toString(), spotColour, onSpot) }
        marker(place(ShopPoint(0.0, 0.0)), "S", startColour, onStart)
    }
}
