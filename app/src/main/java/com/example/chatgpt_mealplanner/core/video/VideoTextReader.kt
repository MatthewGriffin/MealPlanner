package com.example.chatgpt_mealplanner.core.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Steps through a video on the phone and reads the writing in it. The reading itself is on the phone; only what
 * the user then chooses to send goes to Claude.
 */
object VideoTextReader {
    /** Captions stay up for a second or more, so two frames a second doesn't miss one. */
    private const val STEP_MS = 500L
    const val MOST_MS = 5 * 60 * 1000L

    private const val FRAME_EDGE_PX = 1280

    /** The captions in order (blank when the video has no writing), with frames when they look unclear. Throws if it can't be opened. */
    suspend fun read(context: Context, video: Uri, onProgress: (Float) -> Unit): VideoRead = withContext(Dispatchers.Default) {
        val retriever = MediaMetadataRetriever()
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            retriever.setDataSource(context, video)
            val length = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?.coerceAtMost(MOST_MS) ?: error("Not a video")
            val frames = mutableListOf<Pair<Long, List<String>>>()
            var confidenceTotal = 0f
            var confidenceCount = 0
            var at = 0L
            while (at < length) {
                currentCoroutineContext().ensureActive()
                retriever.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 1080, 1920)?.let { bitmap ->
                    val read = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
                    frames += at to read.textBlocks.flatMap { block -> block.lines.map { it.text } }
                    read.textBlocks.forEach { block -> block.lines.forEach { confidenceTotal += it.confidence; confidenceCount++ } }
                    bitmap.recycle()
                }
                at += STEP_MS
                onProgress((at.toFloat() / length).coerceAtMost(1f))
            }
            val text = OnScreenText.merge(frames)
            val reason = if (text.isBlank()) null
            else VideoTextQuality.unclearReason(text, if (confidenceCount > 0) confidenceTotal / confidenceCount else null)
            if (reason == null) return@withContext VideoRead(text)
            val moments = VideoTextQuality.momentsToShow(frames.map { (at, lines) -> at to lines.sumOf { it.length } })
                .ifEmpty { listOf(0L, length / 2) }
            val pictures = moments.mapNotNull { at ->
                currentCoroutineContext().ensureActive()
                retriever.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST, FRAME_EDGE_PX, FRAME_EDGE_PX)?.let { bitmap ->
                    val out = ByteArrayOutputStream()
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    bitmap.recycle()
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                }
            }
            VideoRead(text, pictures, reason)
        } finally {
            recognizer.close()
            retriever.release()
        }
    }
}
