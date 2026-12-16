package com.example.chatgpt_mealplanner.core.video

/** What was taken from a video: the writing, what was said (both may be blank), and frames from across it (JPEG, base64). */
data class VideoRead(
    val text: String,
    val framesJpegBase64: List<String> = emptyList(),
    val speech: String = "",
    /** The language whose speech pack would let the sound be read, or null when none is needed. */
    val speechPackNeeded: String? = null,
    /** The video has sound, but this phone couldn't write down what is said. */
    val speechUnreadable: Boolean = false
) {
    /** The writing and the words said, labelled, as sent to Claude and shown in the chat. */
    val words: String
        get() = listOf(text, if (speech.isBlank()) "" else "Said in the video: $speech")
            .filter { it.isNotBlank() }.joinToString("\n\n")
}
