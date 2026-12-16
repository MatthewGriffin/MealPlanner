package com.example.chatgpt_mealplanner.core.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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

    /** The captions in order (blank when the video has no writing) and frames from across it. Throws if it can't be opened. */
    suspend fun read(context: Context, video: Uri, onProgress: (Float) -> Unit, onListening: () -> Unit = {}): VideoRead = withContext(Dispatchers.Default) {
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
            val moments = VideoMoments.toShow(frames.map { (at, lines) -> at to lines.sumOf { it.length } }, length)
            val pictures = moments.mapIndexedNotNull { index, at ->
                currentCoroutineContext().ensureActive()
                retriever.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST, FRAME_EDGE_PX, FRAME_EDGE_PX)?.let { bitmap ->
                    val stamped = bitmap.copy(Bitmap.Config.ARGB_8888, true)
                    stamp(stamped, "${index + 1}/${moments.size}  ${at / 60000}:${"%02d".format(at / 1000 % 60)}")
                    val out = ByteArrayOutputStream()
                    stamped.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    stamped.recycle()
                    bitmap.recycle()
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                }
            }
            onListening()
            val heard = VideoSpeechReader.read(context, video)
            VideoRead(
                OnScreenText.merge(frames), pictures,
                speech = (heard as? VideoSpeechReader.Result.Heard)?.words.orEmpty(),
                speechPackNeeded = (heard as? VideoSpeechReader.Result.NeedsSpeechPack)?.language,
                speechUnreadable = heard is VideoSpeechReader.Result.Unavailable
            )
        } finally {
            recognizer.close()
            retriever.release()
        }
    }

    /** The frame's place in the video, written in its corner so the steps are read in order. */
    private fun stamp(frame: Bitmap, label: String) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = frame.width / 22f; color = Color.WHITE }
        val pad = paint.textSize / 3
        val canvas = Canvas(frame)
        canvas.drawRect(0f, 0f, paint.measureText(label) + pad * 2, paint.textSize + pad * 2, Paint().apply { color = Color.BLACK })
        canvas.drawText(label, pad, paint.textSize + pad / 2, paint)
    }
}
