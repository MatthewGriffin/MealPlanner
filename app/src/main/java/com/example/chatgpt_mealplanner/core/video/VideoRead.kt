package com.example.chatgpt_mealplanner.core.video

/** What was read from a video: the writing, and a few frames (JPEG, base64) when the writing looked unclear. */
data class VideoRead(
    val text: String,
    val framesJpegBase64: List<String> = emptyList(),
    /** Why frames are included, or null when they aren't. */
    val unclearReason: String? = null
)
