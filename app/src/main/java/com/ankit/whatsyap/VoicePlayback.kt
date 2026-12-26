package com.ankit.whatsyap

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.*
import android.os.Build
import android.os.PowerManager
import androidx.annotation.MainThread
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class Playback(val key: String, val playing: Boolean, val position: Int, val duration: Int, val speed: Float)

/** The one sound the app plays from a chat. Starting another ends the first. Main thread only. */
internal object VoicePlayback {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val current = MutableStateFlow<Playback?>(null)
    val state = current.asStateFlow()
    private var session: Session? = null
    private var speed = 1f

    @MainThread
    fun toggle(context: Context, key: String, seconds: Int, file: File, onFailed: () -> Unit) {
        val open = session
        if (open != null && current.value?.key == key) {
            if (current.value?.playing == true) open.pause() else open.play()
            return
        }
        stop()
        current.value = Playback(key, false, 0, seconds * 1000, speed)
        // Known before it starts, because a missing file fails right inside start.
        val next = Session(context.applicationContext, file) { stop(); onFailed() }
        session = next
        next.start()
    }

    fun pause() { session?.pause() }
    fun seek(position: Int) { session?.seek(position) }
    fun nextSpeed() {
        speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
        current.update { it?.copy(speed = speed) }
        session?.applySpeed()
    }

    fun stop() {
        session?.close()
        session = null
        current.value = null
    }

    private class Session(private val context: Context, private val file: File, private val fail: () -> Unit) : SensorEventListener {
        private val audio = context.getSystemService(AudioManager::class.java)
        private val sensors = context.getSystemService(SensorManager::class.java)
        private val proximity = sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        private var player: MediaPlayer? = null
        private var ticker: Job? = null
        private var held = false
        private var closed = false
        private var atEar = false
        private var ready = false
        private var wanted = false // What the user asked for while the player is still opening.
        // Turns the screen off at the ear, as during a call. Android releases it when the phone moves away.
        private val dark = context.getSystemService(PowerManager::class.java)
            ?.takeIf { it.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) }
            ?.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "whatsyap:voice")?.apply { setReferenceCounted(false) }
        private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes(false)).setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { if (it < 0) pause() }.build()

        fun start() {
            wanted = true
            scope.launch {
                // Held for as long as it plays, so the cache can't remove the file underneath.
                try { MediaCache.hold(file) } catch (_: IllegalStateException) { if (!closed) fail(); return@launch }
                if (closed) MediaCache.release(file) else { held = true; open(0, autoplay = wanted) }
            }
        }

        private fun attributes(ear: Boolean) = AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setUsage(if (ear) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA).build()

        // A player keeps the output it was opened with, so changing it means opening a new one.
        private fun open(from: Int, autoplay: Boolean) {
            player?.release()
            ready = false
            wanted = autoplay
            val next = MediaPlayer().also { player = it }
            next.setAudioAttributes(attributes(atEar))
            next.setOnPreparedListener {
                if (it !== player) return@setOnPreparedListener
                ready = true
                if (from > 0) it.seekTo(from)
                current.update { p -> p?.copy(duration = it.duration.coerceAtLeast(1), position = from) }
                if (wanted) play()
            }
            next.setOnCompletionListener { if (it === player) VoicePlayback.stop() }
            next.setOnErrorListener { it, _, _ -> if (it === player) fail(); true }
            try {
                next.setDataSource(file.path)
                next.prepareAsync()
            } catch (_: Exception) { fail() }
        }

        fun play() {
            wanted = true
            val target = player?.takeIf { ready } ?: return
            if (audio?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_FAILED) return
            target.start()
            applySpeed()
            current.update { it?.copy(playing = true) }
            if (!headset()) {
                proximity?.let { sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
                dark?.acquire(VOICE_LIMIT_MS)
            }
            ticker?.cancel()
            ticker = scope.launch {
                while (isActive) {
                    current.update { it?.copy(position = target.currentPosition) }
                    delay(100)
                }
            }
        }

        fun pause() {
            wanted = false
            ticker?.cancel()
            if (ready && current.value?.playing == true) player?.pause()
            current.update { it?.copy(playing = false) }
            idle()
        }

        fun seek(position: Int) {
            if (ready) player?.seekTo(position)
            current.update { it?.copy(position = position) }
        }

        // Setting a speed also starts a paused player, so only ever touch one that is playing.
        fun applySpeed() {
            val target = player?.takeIf { ready && it.isPlaying } ?: return
            runCatching { target.playbackParams = target.playbackParams.setSpeed(speed) }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        override fun onSensorChanged(event: SensorEvent) {
            val near = event.values[0] < minOf(5f, event.sensor.maximumRange)
            if (near == atEar || headset()) return
            val at = current.value?.position ?: return
            if (near) {
                atEar = true
                route(ear = true)
                open(maxOf(0, at - 1000), autoplay = true) // Moving the phone took a moment.
            } else {
                // Taken from the ear: never carry on aloud by itself.
                pause()
                atEar = false
                route(ear = false)
                open(at, autoplay = false)
            }
        }

        private fun headset() = audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty().any {
            it.type in listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET,
                26 /* BLE headset, API 31 */)
        }

        @Suppress("DEPRECATION")
        private fun route(ear: Boolean) {
            val audio = audio ?: return
            optionalWork("earpiece") {
                audio.mode = if (ear) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
                if (Build.VERSION.SDK_INT < 31) audio.isSpeakerphoneOn = false
                else if (!ear) audio.clearCommunicationDevice()
                else audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                    ?.let(audio::setCommunicationDevice)
            }
        }

        private fun idle() {
            // While at the ear, the sensor still has to notice the phone moving away.
            if (!atEar) sensors?.unregisterListener(this)
            if (dark?.isHeld == true) dark.release()
            audio?.abandonAudioFocusRequest(focus)
        }

        fun close() {
            closed = true
            ticker?.cancel()
            sensors?.unregisterListener(this)
            idle()
            if (atEar) route(ear = false)
            atEar = false
            player?.release()
            player = null
            if (held) MediaCache.release(file)
            held = false
        }
    }
}

private fun <T> Array<T>?.orEmpty(): List<T> = this?.toList().orEmpty()
