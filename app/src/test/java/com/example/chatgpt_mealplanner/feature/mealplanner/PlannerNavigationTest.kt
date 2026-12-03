package com.example.chatgpt_mealplanner.feature.mealplanner

import com.example.chatgpt_mealplanner.feature.mealplanner.MealPlannerTab
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class PlannerNavigationTest {

    @Test
    fun plannerOverview_definesBothTabs() {
        val tabs = MealPlannerTab.entries.toTypedArray()
        assertEquals(2, tabs.size)
        assertEquals("Meal Plan", tabs[0].displayName)
        assertEquals("History", tabs[1].displayName)
    }

    @Test
    fun plannerState_defaultsToPlannerTab() {
        val state = MealPlannerUiState()
        assertEquals(MealPlannerTab.PLANNER, state.activeTab)
        assertEquals(true, state.isMealPlanLoading)
    }

    @Test
    fun plannerState_tabSelectionUpdatesActiveTab() {
        val state = MealPlannerUiState(activeTab = MealPlannerTab.HISTORY)
        assertEquals(MealPlannerTab.HISTORY, state.activeTab)
    }
}
