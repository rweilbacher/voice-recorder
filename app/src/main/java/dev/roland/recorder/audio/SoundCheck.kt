package dev.roland.recorder.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SoundCheckState(
    val phase: Phase = Phase.Idle,
    val levels: List<Float> = emptyList(),
    val message: String? = null,
) {
    enum class Phase { Idle, Connecting, Listening, Playing }
}

/** Hold to record, let go to hear it. The sound only ever lives in memory. */
class SoundCheck(private val router: MicRouter) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(SoundCheckState())
    val state = _state.asStateFlow()

    @Volatile private var held = false
    private var job: Job? = null

    @Synchronized
    fun press(mic: Mic) {
        val previous = job
        held = true
        job = scope.launch {
            previous?.cancelAndJoin()
            var message: String? = null
            try {
                message = run(mic)
            } catch (e: IllegalStateException) {
                Log.e("SoundCheck", "Sound check failed", e)
                message = "Microphone unavailable"
            } finally {
                router.closeBluetooth()
                _state.value = SoundCheckState(message = message)
            }
        }
    }

    fun release() {
        held = false
    }

    /** Ends any test at once and frees the microphone. */
    suspend fun cancel() {
        held = false
        job?.cancelAndJoin()
        _state.value = SoundCheckState()
    }

    private suspend fun run(mic: Mic): String? {
        if (mic == Mic.Bluetooth) {
            _state.value = SoundCheckState(SoundCheckState.Phase.Connecting)
            if (!router.openBluetooth()) return "Bluetooth mic didn't connect"
        }
        if (!held) return if (mic == Mic.Bluetooth) "Hold until you see the level move" else "Hold, speak, then let go"

        val pcm = ShortArray(SAMPLE_RATE * MAX_SECONDS)
        var count = 0
        val recorder = openMic()
        try {
            recorder.preferredDevice = router.input(mic)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val levels = Levels()
            while (held && count + CHUNK <= pcm.size && currentCoroutineContext().isActive) {
                val n = recorder.read(pcm, count, CHUNK)
                check(n >= 0)
                _state.value = SoundCheckState(SoundCheckState.Phase.Listening, levels.add(Levels.bar(Levels.peak(pcm, n, count))))
                count += n
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }
        if (count < SAMPLE_RATE * 3 / 10) return "Hold, speak, then let go"

        if (mic == Mic.Bluetooth) {
            // Give the headset time to change from call mode back to music mode.
            router.closeBluetooth()
            delay(900)
        }
        play(pcm, count)
        return verdict(Levels.db(Levels.peak(pcm, count)))
    }

    private suspend fun play(pcm: ShortArray, count: Int) {
        val format = AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val track = AudioTrack(attributes, format, count * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE)
        try {
            track.write(pcm, 0, count)
            track.play()
            val levels = Levels()
            var shown = 0
            var stalled = 0
            while (currentCoroutineContext().isActive && stalled < 40) {
                val head = track.playbackHeadPosition
                if (head >= count - CHUNK / 4) break
                while (shown + CHUNK <= head) {
                    _state.value = SoundCheckState(SoundCheckState.Phase.Playing, levels.add(Levels.bar(Levels.peak(pcm, CHUNK, shown))))
                    shown += CHUNK
                    stalled = 0
                }
                stalled++
                delay(25)
            }
            delay(150) // Let the last bit leave the speaker.
        } finally {
            track.release()
        }
    }

    companion object {
        const val MAX_SECONDS = 30
        private const val CHUNK = SAMPLE_RATE / 20

        fun verdict(peakDb: Float): String = when {
            peakDb > -1f -> "Too loud, move back a little"
            peakDb < -30f -> "Very quiet, move closer"
            else -> "Level is good"
        }
    }
}
