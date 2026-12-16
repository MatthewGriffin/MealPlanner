package com.example.chatgpt_mealplanner.core.video

/**
 * Turns decoded 16-bit sound into the single channel at [OUT_HZ] the speech recogniser is given. Feed it the
 * pieces in order; it remembers where it had got to between them.
 */
class Pcm(private val inHz: Int, private val channels: Int) {
    private var position = 0.0
    private var previous = 0

    /** [samples] holds whole frames, channels interleaved. */
    fun toMono16k(samples: ShortArray): ShortArray {
        val frames = samples.size / channels
        if (frames == 0) return ShortArray(0)
        val mono = IntArray(frames) { f -> (0 until channels).sumOf { samples[f * channels + it].toInt() } / channels }
        val step = inHz.toDouble() / OUT_HZ
        val out = ArrayList<Short>((frames / step).toInt() + 1)
        // Position -1 is the last frame of the piece before, so there is no gap or click at the join.
        while (position <= frames - 1) {
            val at = kotlin.math.floor(position).toInt()
            val part = position - at
            val from = if (at < 0) previous else mono[at]
            val to = mono[(at + 1).coerceAtMost(frames - 1)]
            out += (from + (to - from) * part).toInt().toShort()
            position += step
        }
        position -= frames
        previous = mono[frames - 1]
        return out.toShortArray()
    }

    companion object {
        const val OUT_HZ = 16_000
    }
}
