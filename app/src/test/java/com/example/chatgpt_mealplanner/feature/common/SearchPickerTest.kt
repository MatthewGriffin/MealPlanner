package com.example.chatgpt_mealplanner.feature.common

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchPickerTest {
    private val options = listOf(
        PickerOption(1, "Chicken breast mini fillets"),
        PickerOption(2, "Frozen onion"),
        PickerOption(3, "Passata", searchText = "sieved tomatoes")
    )

    private fun found(query: String) = searchOptions(options, query).map { it.value }

    @Test fun wordsMatchInAnyOrderAndPartWordsCount() {
        assertEquals(listOf(1), found("breast chick"))
        assertEquals(listOf(2), found("ONI"))
        assertEquals(listOf(3), found("tomato"))
        assertEquals(emptyList<Int>(), found("chicken onion"))
    }

    @Test fun nothingTypedShowsEverythingInTheGivenOrder() {
        assertEquals(listOf(1, 2, 3), found("  "))
    }
}
