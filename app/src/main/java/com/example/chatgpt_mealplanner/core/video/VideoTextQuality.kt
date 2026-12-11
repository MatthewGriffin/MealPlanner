package com.example.chatgpt_mealplanner.core.video

/**
 * Decides whether the writing read from a video can be trusted on its own. When it can't (little text, one word
 * per caption, shaky reading, hardly any cooking words), a few frames go to Claude too so it can read them itself.
 */
object VideoTextQuality {
    private const val LEAST_CAPTIONS = 4
    private const val LEAST_COOKING_WORDS = 3
    private const val LEAST_CONFIDENCE = 0.8f

    private val cooking = Regex(
        "\\b(\\d+\\s?(g|kg|ml|l|oz|lb|cups?|tbsp|tsp|tablespoons?|teaspoons?|cloves?|minutes?|mins?|hours?)|" +
            "cups?|tbsp|tsp|tablespoons?|teaspoons?|pinch|cloves?|salt|pepper|oil|butter|flour|sugar|egg|eggs|milk|water|" +
            "garlic|onion|chicken|beef|rice|pasta|cheese|sauce|mix|stir|bake|boil|fry|add|chop|slice|cook|simmer|season|" +
            "ingredients?|method|steps?|serves?)\\b",
        RegexOption.IGNORE_CASE
    )

    /** Why the writing looks unclear, or null when it looks fine. [text] is [OnScreenText.merge]'s output. */
    fun unclearReason(text: String, averageConfidence: Float?): String? {
        val captions = text.lines().map { it.replaceFirst(Regex("^\\d+:\\d{2}\\s+"), "").trim() }.filter { it.isNotEmpty() }
        if (captions.size < LEAST_CAPTIONS) return "very little writing was found"
        val words = captions.sumOf { it.split(Regex("\\s+")).size }.toDouble() / captions.size
        if (captions.size >= 6 && words < 2.5) return "the captions are a word or two at a time"
        if (cooking.findAll(text).count() < LEAST_COOKING_WORDS) return "it has few cooking words"
        if (averageConfidence != null && averageConfidence < LEAST_CONFIDENCE) return "the reading was not confident"
        return null
    }

    /** Up to [most] moments to show Claude: those with the most writing, kept at least [apartMs] from each other, in time order. */
    fun momentsToShow(textPerFrame: List<Pair<Long, Int>>, most: Int = 6, apartMs: Long = 3000): List<Long> {
        val chosen = mutableListOf<Long>()
        for ((at, _) in textPerFrame.sortedByDescending { it.second }) {
            if (chosen.size >= most) break
            if (chosen.none { kotlin.math.abs(it - at) < apartMs }) chosen += at
        }
        return chosen.sorted()
    }
}
