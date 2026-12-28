package dev.roland.recorder.transcribe

import android.content.Context
import android.util.Log
import dev.roland.recorder.audio.Decoder
import dev.roland.recorder.audio.RecordingState
import dev.roland.recorder.data.Recording
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

sealed interface Transcript {
    /** [progress] goes from 0 to 1, or is null while nothing can be measured. */
    data class Working(val step: Step, val progress: Float? = null) : Transcript
    data class Done(val text: String) : Transcript
    data class Failed(val reason: String) : Transcript

    enum class Step(val label: String) { Waiting("Waiting"), Model("Downloading the speech model"), Text("Transcribing") }
}

/** Each model has its own transcript of a recording, so that they can be compared. */
data class TranscriptKey(val recording: Long, val model: SpeechModel)

/** Makes and keeps the transcripts, one recording at a time. They live in the app's private storage. */
class Transcriptions(private val context: Context, private val recording: () -> StateFlow<RecordingState>) {
    private val dir = File(context.filesDir, "transcripts").apply { mkdirs() }
    private val models = ModelStore(File(context.filesDir, "speech-model"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val oneAtATime = Mutex()
    private val jobs = HashMap<TranscriptKey, Job>()

    private val _states = MutableStateFlow<Map<TranscriptKey, Transcript>>(emptyMap())
    val states = _states.asStateFlow()
    private val _readyModels = MutableStateFlow(SpeechModel.entries.filter(models::isReady).toSet())
    val readyModels = _readyModels.asStateFlow()

    private fun key(recording: Recording, model: SpeechModel) = TranscriptKey(recording.id, model)

    private fun file(recording: Recording, model: SpeechModel): File {
        val name = "${recording.id}-${recording.sizeBytes}"
        // Parakeet was the only model at first, so its files carry no model name.
        return File(dir, if (model == SpeechModel.Parakeet) "$name.txt" else "$name.${model.folder}.txt")
    }

    /** Shows the stored transcripts, if there are any. */
    fun load(recording: Recording) {
        scope.launch(Dispatchers.IO) {
            val stored = SpeechModel.entries.mapNotNull { model ->
                file(recording, model).takeIf { it.exists() }?.let { key(recording, model) to Transcript.Done(it.readText()) }
            }
            // In one go, so that the screen doesn't jump from one to the other. What is already there wins.
            _states.update { stored.toMap() + it }
        }
    }

    @Synchronized
    fun add(recording: Recording, model: SpeechModel) {
        val key = key(recording, model)
        if (jobs[key]?.isActive == true) return
        set(key, Transcript.Working(Transcript.Step.Waiting))
        jobs[key] = scope.launch { oneAtATime.withLock { run(recording, model) } }
    }

    @Synchronized
    fun cancel(recording: Recording, model: SpeechModel) {
        val key = key(recording, model)
        jobs.remove(key)?.cancel()
        _states.update { it - key }
        load(recording)
    }

    @Synchronized
    fun cancelAll() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        _states.update { all -> all.filterValues { it !is Transcript.Working } }
    }

    @Synchronized
    fun forget(recording: Recording) {
        for (model in SpeechModel.entries) {
            jobs.remove(key(recording, model))?.cancel()
            file(recording, model).delete()
        }
        _states.update { all -> all.filterKeys { it.recording != recording.id } }
    }

    private suspend fun run(recording: Recording, model: SpeechModel) {
        val key = key(recording, model)
        val sound = File(context.cacheDir, "speech-${recording.id}.pcm")
        try {
            if (!models.isReady(model)) {
                set(key, Transcript.Working(Transcript.Step.Model, 0f))
                models.install(model) { report(key, Transcript.Step.Model, it) }
                _readyModels.update { it + model }
            }
            set(key, Transcript.Working(Transcript.Step.Text, 0f))
            SpeechFile.Writer(sound).use { writer ->
                Decoder.decode(context, recording.uri, recording.durationMs, { report(key, Transcript.Step.Text, it * DECODE_SHARE) }) { samples, n -> writer.add48k(samples, n) }
            }
            val transcriber: Transcriber = LocalTranscriber({ models.open(model) }, pauseModel()) {
                // Recording always goes first, so that it never stutters.
                this.recording().first { it.phase == RecordingState.Phase.Idle }
            }
            val text = SpeechFile(sound).use { speech ->
                transcriber.transcribe(speech) { report(key, Transcript.Step.Text, DECODE_SHARE + it * (1 - DECODE_SHARE)) }
            }
            if (text.isBlank()) return set(key, Transcript.Failed("No speech found in this recording"))
            file(recording, model).writeText(text)
            set(key, Transcript.Done(text))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelStore.NoSpaceException) {
            set(key, Transcript.Failed("The speech model needs ${"%.1f".format(e.needed / 1e9)} GB of free space while it installs"))
        } catch (e: IOException) {
            Log.e("Transcriptions", "Failed", e)
            set(key, Transcript.Failed(if (models.isReady(model)) "Couldn't read this recording" else "The download stopped. Try again to continue it."))
        } catch (e: Exception) {
            Log.e("Transcriptions", "Failed", e)
            set(key, Transcript.Failed("Couldn't transcribe this recording"))
        } finally {
            sound.delete()
        }
    }

    /** The speech library can only open files, not things inside the app package. */
    private fun pauseModel(): File {
        val file = File(context.filesDir, "silero_vad.onnx")
        if (!file.exists()) {
            val partial = File(context.filesDir, "silero_vad.tmp")
            context.assets.open("silero_vad.onnx").use { input -> partial.outputStream().use(input::copyTo) }
            partial.renameTo(file)
        }
        return file
    }

    private fun set(key: TranscriptKey, state: Transcript) = _states.update { it + (key to state) }

    /** Only touches a running transcript, and only in steps that can be seen. */
    private fun report(key: TranscriptKey, step: Transcript.Step, progress: Float) = _states.update { all ->
        val now = all[key] as? Transcript.Working ?: return@update all
        if (now.step == step && progress - (now.progress ?: 0f) < 0.005f) all
        else all + (key to Transcript.Working(step, progress))
    }

    private companion object {
        const val DECODE_SHARE = 0.05f
    }
}
