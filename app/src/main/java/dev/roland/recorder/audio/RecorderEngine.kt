package dev.roland.recorder.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class RecordingState(
    val phase: Phase = Phase.Idle,
    val elapsedMs: Long = 0,
    val levels: List<Float> = emptyList(),
    /** The microphone Android is really using, which can differ from the one that was asked for. */
    val activeMic: Mic? = null,
    val switching: Boolean = false,
) {
    enum class Phase { Idle, Starting, Recording, Paused }
}

@SuppressLint("MissingPermission") // The UI asks for the microphone before anything here is called.
fun openMic(): AudioRecord {
    val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val record = AudioRecord.Builder()
        .setAudioSource(MediaRecorder.AudioSource.MIC)
        .setAudioFormat(
            AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
        )
        .setBufferSizeInBytes(maxOf(min * 2, SAMPLE_RATE)) // At least half a second, so a slow moment loses nothing.
        .build()
    if (record.state != AudioRecord.STATE_INITIALIZED) {
        record.release()
        error("The microphone is not available")
    }
    return record
}

/** Records to a crash-safe working file and hands it to the [saver] when stopped. */
class RecorderEngine(private val router: MicRouter, private val saver: BackgroundSaver) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workDir = saver.workDir

    private val _state = MutableStateFlow(RecordingState())
    val state = _state.asStateFlow()
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    @Volatile private var stopRequested = false
    @Volatile private var paused = false
    @Volatile private var record: AudioRecord? = null
    private var switchJob: Job? = null

    @Synchronized
    fun start(mic: Mic) {
        if (_state.value.phase != RecordingState.Phase.Idle) return
        stopRequested = false
        paused = false
        _state.value = RecordingState(RecordingState.Phase.Starting)
        scope.launch { run(mic) }
    }

    fun stop() {
        stopRequested = true
    }

    fun togglePause() {
        paused = !paused
    }

    /** Changes microphone without interrupting the recording. */
    @Synchronized
    fun switchTo(mic: Mic) {
        val current = record ?: return
        val previous = switchJob
        _state.update { it.copy(switching = true) }
        switchJob = scope.launch {
            previous?.cancelAndJoin()
            try {
                if (mic == Mic.Bluetooth && !router.openBluetooth()) {
                    _messages.send("Bluetooth mic didn't connect. Still using the phone mic.")
                } else {
                    current.preferredDevice = router.input(mic)
                    if (mic == Mic.Phone) router.closeBluetooth()
                }
            } finally {
                if (isActive) _state.update { it.copy(switching = false) }
            }
        }
    }

    private suspend fun run(mic: Mic) {
        Log.i(TAG, "Starting with $mic")
        val file = File(workDir, "${System.currentTimeMillis()}.aac")
        var failure: Throwable? = null
        try {
            val ready = mic == Mic.Phone || router.openBluetooth()
            if (!ready) _messages.send("Bluetooth mic didn't connect. Recording with the phone mic.")
            if (!stopRequested) capture(file, if (ready) mic else Mic.Phone)
        } catch (e: Exception) {
            Log.e(TAG, "Recording stopped early", e)
            failure = e
        }
        switchJob?.cancelAndJoin()
        router.closeBluetooth()
        if (file.length() > 0) {
            saver.save(file, _state.value.elapsedMs) { succeeded -> if (!succeeded) _messages.send(SAVE_FAILED) }
            if (failure != null) _messages.send("Recording stopped early. Everything up to that point is kept.")
        } else {
            file.delete()
            _messages.send(
                if (failure != null) "Couldn't record. Another app may be using the microphone."
                else "Stopped before the microphone started, so nothing was recorded.",
            )
        }
        _state.value = RecordingState()
    }

    private fun capture(file: File, mic: Mic) {
        val recorder = openMic()
        try {
            AacEncoder(file).use { encoder ->
                recorder.preferredDevice = router.input(mic)
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "The microphone is busy" }
                record = recorder
                val pcm = ShortArray(SAMPLE_RATE / 20)
                val levels = Levels()
                var samples = 0L
                while (!stopRequested) {
                    val n = recorder.read(pcm, 0, pcm.size)
                    if (n < 0) error("Microphone read failed ($n)")
                    if (samples == 0L) Log.i(TAG, "First sound arrived")
                    val hold = paused
                    if (!hold && n > 0) {
                        encoder.write(pcm, n)
                        samples += n
                    }
                    val bars = if (hold) null else levels.add(Levels.bar(Levels.peak(pcm, n)))
                    val active = router.micOf(recorder.routedDevice)
                    _state.update {
                        it.copy(
                            phase = if (hold) RecordingState.Phase.Paused else RecordingState.Phase.Recording,
                            elapsedMs = samples * 1000 / SAMPLE_RATE,
                            levels = bars ?: it.levels,
                            activeMic = active,
                        )
                    }
                }
            }
        } finally {
            record = null
            runCatching { recorder.stop() }
            recorder.release()
        }
    }

    /** Saves recordings that were cut off, for example because the phone switched off. */
    fun recover() {
        if (_state.value.phase != RecordingState.Phase.Idle) return
        scope.launch {
            workDir.listFiles { f -> f.extension == "aac" && f.length() > 0 }.orEmpty().filterNot(saver::isSaving).forEach { file ->
                saver.save(file, 0) { succeeded -> _messages.send(if (succeeded) "Recovered a recording that was cut off." else SAVE_FAILED) }
            }
        }
    }

    private companion object {
        const val TAG = "RecorderEngine"
        const val SAVE_FAILED = "Couldn't save the recording. The app will try again next time it opens."
    }
}
