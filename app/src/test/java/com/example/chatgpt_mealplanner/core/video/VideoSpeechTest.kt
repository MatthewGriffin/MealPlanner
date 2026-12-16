package com.example.chatgpt_mealplanner.core.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoSpeechTest {
    @Test fun ownLanguageIsPreferredThenAnyKindOfIt() {
        assertEquals("en-GB", VideoSpeechReader.pick("en-GB", listOf("en-US", "en-GB")))
        assertEquals("en-US", VideoSpeechReader.pick("en-GB", listOf("de-DE", "en-US")))
        assertNull(VideoSpeechReader.pick("fr-FR", listOf("en-US")))
    }

    @Test fun whatWasSaidIsSetApartFromWhatWasWritten() {
        assertEquals("0:01 Flour\n\nSaid in the video: add two eggs", VideoRead("0:01 Flour", speech = "add two eggs").words)
        assertEquals("Said in the video: add two eggs", VideoRead("", speech = "add two eggs").words)
        assertEquals("0:01 Flour", VideoRead("0:01 Flour").words)
    }
}
