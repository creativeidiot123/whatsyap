package com.ankit.whatsyap

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import java.util.Locale
import kotlinx.coroutines.*

internal class LanguageMissing : Exception()

/** Turns a voice note into text with Android's own recognizer. The sound never leaves the phone. */
internal object VoiceText {
    private const val RATE = 16_000
    private const val LIMIT_MS = 180_000L

    fun available(context: Context) = Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    @RequiresApi(33)
    suspend fun read(context: Context, file: File): String = withTimeout(LIMIT_MS) {
        val (input, output) = withContext(Dispatchers.IO) { ParcelFileDescriptor.createPipe().let { it[0] to it[1] } }
        try {
            coroutineScope {
                val feed = launch { feed(file, output) }
                try { withContext(Dispatchers.Main) { recognize(context, input) } } finally { feed.cancel() }
            }
        } finally { input.close(); output.close() }
    }

    /**
     * The recognizer may stop listening early and leave the pipe full. A blocked write can't be
     * cancelled, so this one never blocks.
     */
    @RequiresApi(30)
    internal suspend fun feed(file: File, output: ParcelFileDescriptor) = withContext(Dispatchers.IO) {
        try {
            val pipe = output.fileDescriptor
            Os.fcntlInt(pipe, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
            decode(file) { data ->
                var sent = 0
                while (sent < data.size) {
                    try { sent += Os.write(pipe, data, sent, data.size - sent) }
                    catch (full: ErrnoException) {
                        if (full.errno != OsConstants.EAGAIN) throw IOException(full)
                        delay(20)
                    }
                }
            }
        } catch (_: IOException) { // Nobody listens any more.
        } finally { output.close() }
    }

    @RequiresApi(33)
    private suspend fun recognize(context: Context, input: ParcelFileDescriptor): String {
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, input)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
            .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        val result = CompletableDeferred<String>()
        val parts = mutableListOf<String>()
        fun keep(bundle: Bundle?) {
            bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                ?.takeIf { it.isNotEmpty() }?.let(parts::add)
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onSegmentResults(segment: Bundle) = keep(segment)
            override fun onEndOfSegmentedSession() { result.complete(parts.joinToString(" ")) }
            override fun onResults(results: Bundle?) { keep(results); result.complete(parts.joinToString(" ")) }
            override fun onError(error: Int) {
                when (error) {
                    // Silence at the end is reported as an error, even after good results.
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> result.complete(parts.joinToString(" "))
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> {
                        runCatching { recognizer.triggerModelDownload(request) }
                        result.completeExceptionally(LanguageMissing())
                    }
                    else -> result.completeExceptionally(IOException("Recognizer error $error"))
                }
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        return try {
            recognizer.startListening(request)
            result.await()
        } finally { recognizer.destroy() }
    }

    /** Writes the sound as 16 kHz mono samples, which is what recognizers are trained on. */
    private suspend fun decode(file: File, write: suspend (ByteArray) -> Unit) {
        val source = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            source.setDataSource(file.path)
            val track = (0 until source.trackCount).first {
                source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            source.selectTrack(track)
            val format = source.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME))).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var resampler = Resampler(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), RATE)
            var fed = false
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!fed) decoder.dequeueInputBuffer(10_000).takeIf { it >= 0 }?.let { index ->
                    val size = source.readSampleData(requireNotNull(decoder.getInputBuffer(index)), 0)
                    fed = size < 0
                    decoder.queueInputBuffer(index, 0, maxOf(size, 0), maxOf(source.sampleTime, 0),
                        if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    if (!fed) source.advance()
                }
                val index = decoder.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val real = decoder.outputFormat
                    resampler = Resampler(real.getInteger(MediaFormat.KEY_SAMPLE_RATE), real.getInteger(MediaFormat.KEY_CHANNEL_COUNT), RATE)
                } else if (index >= 0) {
                    val samples = ShortArray(info.size / 2)
                    val buffer = requireNotNull(decoder.getOutputBuffer(index))
                    buffer.position(info.offset)
                    buffer.order(ByteOrder.nativeOrder()).asShortBuffer().get(samples)
                    decoder.releaseOutputBuffer(index, false)
                    write(resampler.convert(samples))
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            codec?.release()
            source.release()
        }
    }
}

/** Averages every input sample that falls into one output sample. Good enough for speech. */
internal class Resampler(private val from: Int, private val channels: Int, private val to: Int) {
    private var clock = 0
    private var sum = 0L
    private var count = 0

    init { require(from >= to && channels in 1..8) }

    fun convert(samples: ShortArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(samples.size)
        for (frame in 0 until samples.size / channels) {
            for (channel in 0 until channels) sum += samples[frame * channels + channel]
            count += channels
            clock += to
            if (clock >= from) {
                clock -= from
                val value = (sum / count).toInt()
                out.write(value and 0xff)
                out.write(value shr 8 and 0xff)
                sum = 0
                count = 0
            }
        }
        return out.toByteArray()
    }
}
