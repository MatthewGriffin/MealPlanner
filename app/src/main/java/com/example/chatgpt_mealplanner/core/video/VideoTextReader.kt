package com.example.chatgpt_mealplanner.core.video

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/** Steps through a video on the phone and reads the writing in it. Nothing is uploaded. */
object VideoTextReader {
    /** Captions stay up for a second or more, so two frames a second doesn't miss one. */
    private const val STEP_MS = 500L
    const val MOST_MS = 5 * 60 * 1000L

    /** The captions in order, or an empty string when the video has no writing. Throws if it can't be opened. */
    suspend fun read(context: Context, video: Uri, onProgress: (Float) -> Unit): String = withContext(Dispatchers.Default) {
        val retriever = MediaMetadataRetriever()
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            retriever.setDataSource(context, video)
            val length = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?.coerceAtMost(MOST_MS) ?: error("Not a video")
            val frames = mutableListOf<Pair<Long, List<String>>>()
            var at = 0L
            while (at < length) {
                currentCoroutineContext().ensureActive()
                retriever.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 1080, 1920)?.let { bitmap ->
                    val read = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
                    frames += at to read.textBlocks.flatMap { block -> block.lines.map { it.text } }
                    bitmap.recycle()
                }
                at += STEP_MS
                onProgress((at.toFloat() / length).coerceAtMost(1f))
            }
            OnScreenText.merge(frames)
        } finally {
            recognizer.close()
            retriever.release()
        }
    }
}
