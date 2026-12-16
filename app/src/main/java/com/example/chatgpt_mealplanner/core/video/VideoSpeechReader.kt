package com.example.chatgpt_mealplanner.core.video

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Writes down what is said in a video, using the phone's own on-device speech recogniser (Android 13 and later).
 * Only that recogniser is ever used: the ordinary one may send the sound to a server, and this app says the video
 * stays on the phone.
 */
object VideoSpeechReader {
    sealed interface Result {
        /** The words said; blank when nothing was made out. */
        data class Heard(val words: String) : Result
        /** The phone can transcribe this language once its speech pack is downloaded. */
        data class NeedsSpeechPack(val language: String) : Result
        /** This phone or video can't be transcribed. */
        data object Unavailable : Result
    }

    /** On top of the video's own length, for the recogniser to start and finish. */
    private const val SPARE_WAIT_MS = 30_000L

    /** Held until the phone has had the speech pack request; a destroyed recogniser can drop it. */
    private var downloader: SpeechRecognizer? = null

    suspend fun read(context: Context, video: Uri): Result {
        return try {
            // A video with no sound has nothing to say, whatever the phone can do.
            val length = soundLengthMs(context, video) ?: return Result.Heard("")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return Result.Unavailable
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return Result.Unavailable
            transcribe(context, video, length)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.Unavailable
        }
    }

    /** Asks the phone to fetch the speech pack named by [Result.NeedsSpeechPack]. The phone shows its own progress. */
    fun downloadSpeechPack(context: Context, language: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        downloader?.destroy()
        downloader = SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also { it.triggerModelDownload(request(language)) }
    }

    /** The sound track's length, or null when the video has none. */
    private suspend fun soundLengthMs(context: Context, video: Uri): Long? = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, video, null)
            val format = extractor.soundTrack()?.let { extractor.getTrackFormat(it) } ?: return@withContext null
            val micros = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else Long.MAX_VALUE
            (micros / 1000).coerceAtMost(VideoTextReader.MOST_MS)
        } finally {
            extractor.release()
        }
    }

    private fun MediaExtractor.soundTrack(): Int? =
        (0 until trackCount).firstOrNull { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }

    /** The installed language to listen for: the phone's own, else another kind of the same one. */
    internal fun pick(wanted: String, installed: List<String>): String? =
        installed.firstOrNull { it.equals(wanted, ignoreCase = true) }
            ?: installed.firstOrNull { it.substringBefore('-').equals(wanted.substringBefore('-'), ignoreCase = true) }

    private fun request(language: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun transcribe(context: Context, video: Uri, lengthMs: Long): Result = withContext(Dispatchers.Main) {
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        var listening: ParcelFileDescriptor? = null
        try {
            val wanted = Locale.getDefault().toLanguageTag()
            val support = support(context, recognizer, request(wanted)) ?: return@withContext Result.Unavailable
            val language = pick(wanted, support.installedOnDeviceLanguages)
                ?: return@withContext pick(wanted, support.supportedOnDeviceLanguages + support.pendingOnDeviceLanguages)
                    ?.let { Result.NeedsSpeechPack(it) } ?: Result.Unavailable

            val (listen, speak) = ParcelFileDescriptor.createPipe()
            listening = listen
            val words = mutableListOf<String>()
            val finished = CompletableDeferred<Boolean>()
            recognizer.setRecognitionListener(object : RecognitionListener {
                fun add(results: Bundle) {
                    results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        ?.takeIf { it.isNotBlank() }?.let { words += it.trim() }
                }
                override fun onSegmentResults(segmentResults: Bundle) = add(segmentResults)
                override fun onResults(results: Bundle) { add(results); finished.complete(true) }
                override fun onEndOfSegmentedSession() { finished.complete(true) }
                override fun onError(error: Int) {
                    // No speech (music only) is a result; anything else means the sound wasn't read.
                    finished.complete(error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            recognizer.startListening(
                request(language)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, listen)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Pcm.OUT_HZ)
                    .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            )
            val feeding = launch(Dispatchers.IO) {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(speak).use { decode(context, video, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The recogniser stopped listening, or the sound couldn't be decoded; keep what was heard.
                }
            }
            val ok = withTimeoutOrNull(lengthMs + SPARE_WAIT_MS) { finished.await() }
            feeding.cancel()
            if (words.isEmpty() && ok != true) Result.Unavailable else Result.Heard(words.joinToString(" "))
        } finally {
            // Closing our end unblocks the writer if the recogniser gave up part way or the user cancelled.
            listening?.close()
            recognizer.destroy()
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun support(context: Context, recognizer: SpeechRecognizer, request: Intent): RecognitionSupport? =
        withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine { waiting ->
                recognizer.checkRecognitionSupport(request, context.mainExecutor, object : RecognitionSupportCallback {
                    override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                        if (waiting.isActive) waiting.resume(recognitionSupport)
                    }
                    override fun onError(error: Int) {
                        if (waiting.isActive) waiting.resume(null)
                    }
                })
            }
        }

    private fun CoroutineScope.decode(context: Context, video: Uri, out: OutputStream) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, video, null)
            val track = extractor.soundTrack() ?: return
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var pcm: Pcm? = null
            var inputDone = false
            while (true) {
                ensureActive()
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                        inputDone = size < 0 || extractor.sampleTime > VideoTextReader.MOST_MS * 1000
                        codec.queueInputBuffer(
                            index, 0, if (inputDone) 0 else size, if (inputDone) 0 else extractor.sampleTime,
                            if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                        )
                        if (!inputDone) extractor.advance()
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index < 0) continue
                val output = codec.outputFormat
                if (output.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    output.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT
                ) error("Unsupported sound")
                val converter = pcm ?: Pcm(
                    output.getInteger(MediaFormat.KEY_SAMPLE_RATE), output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                ).also { pcm = it }
                val buffer = codec.getOutputBuffer(index)!!.order(ByteOrder.LITTLE_ENDIAN)
                buffer.position(info.offset).limit(info.offset + info.size)
                val samples = ShortArray(info.size / 2).also { buffer.asShortBuffer().get(it) }
                codec.releaseOutputBuffer(index, false)
                val mono = converter.toMono16k(samples)
                val bytes = ByteBuffer.allocate(mono.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                bytes.asShortBuffer().put(mono)
                out.write(bytes.array())
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally {
            codec?.release()
            extractor.release()
        }
    }
}
