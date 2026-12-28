package com.ankit.whatsyap

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.*

internal const val VOICE_LIMIT_MS = 15 * 60_000L
private const val TICK_MS = 100L

/** One recording at a time. The coroutine owns the microphone, so ending it always frees it. */
internal class VoiceRecorder(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onActivity: (Boolean) -> Unit,
    private val onReady: suspend (File, MediaSpec) -> Unit,
    private val onError: () -> Unit,
    /** False for a sound that has to be an ordinary audio file. */
    private val voice: Boolean = true,
    private val limit: Long = VOICE_LIMIT_MS,
) {
    enum class Mode { Idle, Held, Locked, Paused }

    var mode by mutableStateOf(Mode.Idle)
        private set
    var seconds by mutableIntStateOf(0)
        private set
    /** Loudness, newest last. Only what the screen can show. */
    val levels = mutableStateListOf<Int>()
    private var job: Job? = null
    private var finish = CompletableDeferred<Unit>()

    fun start(held: Boolean) {
        if (job?.isCompleted == false) return
        VoicePlayback.stop()
        mode = if (held) Mode.Held else Mode.Locked
        seconds = 0
        levels.clear()
        finish = CompletableDeferred()
        job = scope.launch {
            var file: File? = null
            onActivity(true)
            try {
                val spec = withFocus {
                    withContext(Dispatchers.IO) { record(File.createTempFile("voice-", ".part", context.cacheDir).also { file = it }) }
                }
                onReady(requireNotNull(file), spec)
                file = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                onError()
            } finally {
                file?.delete()
                mode = Mode.Idle
                onActivity(false)
            }
        }
    }

    fun lock() { if (mode == Mode.Held) mode = Mode.Locked }
    fun togglePause() {
        mode = when (mode) { Mode.Locked -> Mode.Paused; Mode.Paused -> Mode.Locked; else -> return }
    }
    /** Android silences the microphone of an app in the background. Keep what is there. */
    fun leave() { if (mode == Mode.Held || mode == Mode.Locked) mode = Mode.Paused }
    fun cancel() { job?.cancel() }

    /** False when there is too little to send. The clip is thrown away then. */
    fun send(): Boolean {
        if (mode == Mode.Idle) return true
        if (seconds < 1) {
            cancel()
            return false
        }
        finish.complete(Unit)
        return true
    }

    private suspend fun <T> withFocus(work: suspend () -> T): T {
        val audio = context.getSystemService(AudioManager::class.java) ?: return work()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build())
            // A phone call takes the microphone. The recording waits for the user.
            .setOnAudioFocusChangeListener { if (it < 0) scope.launch { leave() } }
            .build()
        audio.requestAudioFocus(request)
        return try { work() } finally { audio.abandonAudioFocusRequest(request) }
    }

    private suspend fun record(file: File): MediaSpec {
        var opus = voice && Build.VERSION.SDK_INT >= 29
        val recorder = try { open(file, opus) } catch (e: Exception) {
            if (!opus || e is SecurityException) throw e
            opus = false
            open(file, false)
        }
        val peaks = ArrayList<Int>()
        var paused = false
        var recorded = 0L
        var since = android.os.SystemClock.elapsedRealtime()
        fun length() = recorded + if (paused) 0 else android.os.SystemClock.elapsedRealtime() - since
        try {
            while (!finish.isCompleted) {
                withTimeoutOrNull(TICK_MS) { finish.await() }
                val hold = mode == Mode.Paused
                if (hold && !paused) {
                    recorded = length()
                    paused = true
                    recorder.pause()
                } else if (!hold && paused) {
                    recorder.resume()
                    since = android.os.SystemClock.elapsedRealtime()
                    paused = false
                }
                if (!paused) {
                    val level = recorder.maxAmplitude
                    peaks += level
                    val total = length()
                    withContext(Dispatchers.Main) {
                        levels += level
                        if (levels.size > SHOWN_LEVELS) levels.removeAt(0)
                        seconds = (total / 1000).toInt()
                        if (total >= limit) mode = Mode.Paused
                    }
                }
            }
            recorder.stop()
        } finally { recorder.release() }
        require(length() >= 1000 && file.length() in 1..MEDIA_LIMIT)
        val duration = (length() / 1000).toInt()
        // Only after the length is known, because that clock is still running.
        if (opus) optionalWork("voice note repacking") { repackVoice(file) }
        // Without Opus, WhatsApp only accepts the clip as an ordinary audio file.
        return if (opus) MediaSpec(MediaKind.Voice, "audio/ogg; codecs=opus", "voice.ogg", file.length(), duration, preview = waveform(peaks))
            else MediaSpec(MediaKind.Audio, "audio/mp4", "recording.m4a", file.length(), duration)
    }

    @Suppress("DEPRECATION")
    private fun open(file: File, opus: Boolean): MediaRecorder {
        val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            if (opus && Build.VERSION.SDK_INT >= 29) {
                recorder.setOutputFormat(MediaRecorder.OutputFormat.OGG)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            } else {
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            }
            recorder.setAudioChannels(1)
            recorder.setAudioSamplingRate(48000)
            recorder.setAudioEncodingBitRate(if (opus) 32000 else 64000)
            recorder.setOutputFile(file)
            recorder.prepare()
            recorder.start()
            return recorder
        } catch (e: Exception) {
            recorder.release()
            throw e
        }
    }

    /** Enough to fill the bar on a tablet. */
    companion object { const val SHOWN_LEVELS = 256 }
}
