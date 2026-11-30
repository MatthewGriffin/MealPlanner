package com.example.chatgpt_mealplanner.core.shopping

import org.junit.Assert.assertEquals
import org.junit.Test

class ShopMapTest {
    private fun item(name: String, x: Double?, y: Double?, rank: Double = 0.5) =
        ShopMap.Item(name, name, if (x != null && y != null) ShopPoint(x, y) else null, rank)

    @Test fun spotsAreNumberedInWalkingOrderAndCloseItemsShareOne() {
        val map = ShopMap.from(listOf(item("Milk", 20.0, 0.0), item("Apples", 2.0, 0.0), item("Pears", 2.5, 0.5)))
        assertEquals(listOf(1, 2), map.spots.map { it.number })
        assertEquals(listOf("Apples", "Pears"), map.spots[0].items.sorted())
        assertEquals(listOf("Milk"), map.spots[1].items)
    }

    @Test fun itemsWithNoPositionAreListedInTheOrderTheyAreFound() {
        val map = ShopMap.from(listOf(item("Bread", null, null, 0.9), item("Eggs", null, null, 0.1)))
        assertEquals(emptyList<ShopMapSpot>(), map.spots)
        assertEquals(listOf("Eggs", "Bread"), map.unplaced)
    }
}
