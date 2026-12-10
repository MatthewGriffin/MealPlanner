package com.example.chatgpt_mealplanner.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.chatgpt_mealplanner.core.database.entity.toEntity
import com.example.chatgpt_mealplanner.core.model.Meal
import com.example.chatgpt_mealplanner.core.model.MealIngredient
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class MealSaveKeepsIngredientsTest {
    @Test
    fun savingOverAMealKeepsItsIngredients() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val meal = Meal(id = "m", date = "2026-12-12", title = "Sunday roast")
        db.mealDao().insertMeal(meal.toEntity())
        db.mealDao().insertMealIngredients(
            listOf(MealIngredient(id = "i", mealId = "m", displayName = "Potatoes", plannedQuantity = 900.0, plannedUnit = QuantityUnit.GRAM).toEntity())
        )

        db.mealDao().insertMeal(meal.copy(date = "2026-12-11").toEntity())

        val saved = db.mealDao().getMealWithIngredients("m")!!
        assertEquals("2026-12-11", saved.meal.date)
        assertEquals("Potatoes", saved.ingredients.single().displayName)
        db.close()
    }
}
