package com.example.chatgpt_mealplanner.core.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmTest {
    @Test fun stereoIsMixedToOneChannel() =
        assertArrayEquals(shortArrayOf(20, 40), Pcm(16_000, 2).toMono16k(shortArrayOf(10, 30, 30, 50)))

    @Test fun aSecondOfSoundStaysASecondHoweverItIsCutUp() {
        val pcm = Pcm(44_100, 1)
        var out = 0
        repeat(100) { out += pcm.toMono16k(ShortArray(441)).size }
        assertTrue("$out", out in 15_990..16_010)
    }

    @Test fun aSteadyLevelStaysSteadyAcrossPieces() {
        val pcm = Pcm(48_000, 1)
        repeat(3) { assertTrue(pcm.toMono16k(ShortArray(1000) { 500 }).drop(1).all { it == 500.toShort() }) }
    }
}
