package com.example.chatgpt_mealplanner.core.video

/** What was taken from a video: the writing (may be blank), and frames from across it (JPEG, base64). */
data class VideoRead(
    val text: String,
    val framesJpegBase64: List<String> = emptyList()
)
