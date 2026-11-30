package com.example.chatgpt_mealplanner.core.shopping

import kotlin.math.hypot

/** A place on the map and what was ticked there. [number] is its place in the suggested walk, from 1. */
data class ShopMapSpot(val number: Int, val point: ShopPoint, val items: List<String>)

/**
 * What has been learned of one shop, ready to draw. [spots] are items the motion sensors placed; [unplaced] are items
 * only known by the order they were ticked in, first found first.
 */
data class ShopMap(val spots: List<ShopMapSpot>, val unplaced: List<String>) {
    /** One remembered item. */
    data class Item(val name: String, val key: String, val point: ShopPoint?, val tickRank: Double)

    companion object {
        /** Items this close are one spot: the sensors can't tell them apart. */
        const val SAME_SPOT_METRES = 1.5

        fun from(items: List<Item>): ShopMap {
            val placed = items.filter { it.point != null }
            val walk = StoreRoute.rankByRoute(placed.associate { it.key to it.point!! })
            val groups = mutableListOf<MutableList<Item>>()
            placed.sortedBy { walk[it.key] }.forEach { item ->
                val near = groups.firstOrNull { group ->
                    val first = group.first().point!!
                    hypot(first.x - item.point!!.x, first.y - item.point.y) <= SAME_SPOT_METRES
                }
                if (near != null) near += item else groups += mutableListOf(item)
            }
            return ShopMap(
                spots = groups.mapIndexed { i, group -> ShopMapSpot(i + 1, group.first().point!!, group.map { it.name }) },
                unplaced = items.filter { it.point == null }.sortedBy { it.tickRank }.map { it.name }
            )
        }
    }
}
