package com.example.chatgpt_mealplanner.feature.chat.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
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
import com.example.chatgpt_mealplanner.core.video.VideoTextReader
import kotlinx.coroutines.CancellationException

/** Shows progress while the writing in a video is read, then hands it on. Cancel stops the reading. */
@Composable
fun VideoReadDialog(video: Uri, onRead: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var progress by remember(video) { mutableStateOf(0f) }
    var problem by remember(video) { mutableStateOf<String?>(null) }

    LaunchedEffect(video) {
        try {
            val text = VideoTextReader.read(context.applicationContext, video) { progress = it }
            if (text.isBlank()) problem = "No writing was found in that video, so there is nothing to make a recipe from."
            else onRead(text)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            problem = "That video couldn't be opened. Try saving or recording it again."
        }
    }

    AlertDialog(
        onDismissRequest = {},
        title = { Text("Reading the video") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(problem ?: "Going through it for the ingredients and steps written on screen. Keep Pantry Pal open.")
                if (problem == null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (problem == null) "Cancel" else "Close") } }
    )
}
