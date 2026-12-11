package com.example.chatgpt_mealplanner.core.video

/**
 * Turns the writing read from many frames of a video into one list: each caption once, in the order it first
 * appeared. The same caption is read again on every frame it stays up, often with small reading mistakes.
 */
object OnScreenText {
    private const val MOST_CHARACTERS = 8000

    private class Caption(var key: String, val firstSeenMs: Long) {
        val readings = mutableMapOf<String, Int>()
        var lastFrame = 0
        fun text(): String = readings.maxByOrNull { it.value }!!.key
    }

    fun merge(frames: List<Pair<Long, List<String>>>): String {
        val captions = mutableListOf<Caption>()
        frames.forEachIndexed { frame, (timeMs, lines) ->
            lines.forEach lines@{ raw ->
                val line = raw.trim().replace(Regex("\\s+"), " ")
                val key = keyOf(line)
                if (key.length < 2 || key == "tiktok") return@lines
                var caption = captions.firstOrNull { same(it, line, key) }
                var halfTyped = false
                if (caption == null && key.length >= 3) {
                    // Words typed onto the screen a few at a time grow from one frame to the next.
                    val justSeen = captions.filter { it.lastFrame == frame - 1 }
                    caption = justSeen.firstOrNull { it.key.length >= 3 && key.startsWith(it.key) }?.also {
                        it.key = key
                        it.readings.clear()
                    }
                    if (caption == null) caption = justSeen.firstOrNull { it.key.startsWith(key) }?.also { halfTyped = true }
                }
                if (caption == null) caption = Caption(key, timeMs).also { captions += it }
                if (!halfTyped) caption.readings.merge(line, 1, Int::plus)
                caption.lastFrame = frame
            }
        }
        val out = StringBuilder()
        for (caption in captions) {
            val seconds = caption.firstSeenMs / 1000
            val line = "%d:%02d %s\n".format(seconds / 60, seconds % 60, caption.text())
            if (out.length + line.length > MOST_CHARACTERS) break
            out.append(line)
        }
        return out.toString().trim()
    }

    private fun keyOf(line: String) = line.lowercase().filter { it.isLetterOrDigit() }

    /** Numbers that start a word. A digit inside one ("fl0ur") is a misread letter. */
    private fun amounts(line: String) = Regex("(?<![\\p{L}\\d])\\d+").findAll(line).map { it.value }.toList()

    /** The same words give or take a misread letter. Different amounts are never the same caption. */
    private fun same(caption: Caption, line: String, key: String): Boolean {
        if (caption.key == key) return true
        if (caption.readings.isEmpty() || amounts(caption.text()) != amounts(line)) return false
        val longest = maxOf(caption.key.length, key.length)
        return longest >= 6 && distance(caption.key, key) <= maxOf(1, longest / 7)
    }

    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val row = IntArray(b.length + 1)
            row[0] = i
            for (j in 1..b.length) {
                row[j] = minOf(row[j - 1] + 1, previous[j] + 1, previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            previous = row
        }
        return previous[b.length]
    }
}
