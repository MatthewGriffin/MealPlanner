package com.example.chatgpt_mealplanner.feature.chat.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.chatgpt_mealplanner.core.video.VideoRead
import com.example.chatgpt_mealplanner.core.video.VideoTextReader
import kotlinx.coroutines.CancellationException

/**
 * Shows progress while the writing in a video is read, then what was read, so the user can check it before it goes to
 * Claude. Cancel stops the reading.
 */
@Composable
fun VideoReadDialog(video: Uri, onRead: (VideoRead) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var progress by remember(video) { mutableStateOf(0f) }
    var problem by remember(video) { mutableStateOf<String?>(null) }
    var read by remember(video) { mutableStateOf<VideoRead?>(null) }

    LaunchedEffect(video) {
        try {
            val result = VideoTextReader.read(context.applicationContext, video) { progress = it }
            if (result.text.isBlank()) problem = "No writing was found in that video, so there is nothing to make a recipe from."
            else read = result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            problem = "That video couldn't be opened. Try saving or recording it again."
        }
    }

    val result = read
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (result == null) "Reading the video" else "Read from the video") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (result == null) {
                    Text(problem ?: "Going through it for the ingredients and steps written on screen. Keep Pantry Pal open.")
                    if (problem == null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                } else {
                    if (result.framesJpegBase64.isNotEmpty()) {
                        Text(
                            "The writing looked unclear (${result.unclearReason}), so ${result.framesJpegBase64.size} pictures from the video will be sent to Claude as well.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Text(
                        result.text,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState())
                    )
                }
            }
        },
        confirmButton = { if (result != null) TextButton(onClick = { onRead(result) }) { Text("Send to Claude") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (problem == null && result == null) "Cancel" else if (result != null) "Don't send" else "Close") } }
    )
}
