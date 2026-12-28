package dev.roland.recorder.transcribe

import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** Turns speech into text. Another implementation could hand the sound to a stronger computer instead. */
fun interface Transcriber {
    suspend fun transcribe(speech: SpeechFile, onProgress: (Float) -> Unit): String
}

/** Does the work on this device, with the engine that [open] loads. */
class LocalTranscriber(private val open: () -> SpeechEngine, private val pauseModel: File, private val beforePiece: suspend () -> Unit = {}) : Transcriber {

    override suspend fun transcribe(speech: SpeechFile, onProgress: (Float) -> Unit): String {
        val spans = findSpeech(speech) { onProgress(it * PAUSES_SHARE) }
        if (spans.isEmpty()) return ""
        return open().use { engine ->
            val pieces = Pieces.split(spans, speech.length, engine.longest)
            Pieces.join(pieces.flatMapIndexed { i, piece ->
                currentCoroutineContext().ensureActive()
                beforePiece()
                onProgress(PAUSES_SHARE + (1 - PAUSES_SHARE) * i / pieces.size)
                read(engine, speech, piece)
            })
        }
    }

    /** If the model skipped part of the piece, which happens when the language changes, it tries again in smaller parts. */
    private fun read(engine: SpeechEngine, speech: SpeechFile, piece: Piece): List<Pair<Piece, String>> {
        val reading = engine.read(speech, piece)
        val halves = (if (reading.complete) null else Pieces.halve(piece)) ?: return listOf(piece to reading.text)
        return read(engine, speech, halves.first) + read(engine, speech, halves.second)
    }

    private suspend fun findSpeech(speech: SpeechFile, onProgress: (Float) -> Unit): List<Span> {
        // Quiet recordings are raised for this step only. The recognizer does better with the original sound.
        val gain = if (speech.level > 0) (0.06f / speech.level).coerceAtMost(1000f) else 1f
        val vad = Vad(
            config = VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = pauseModel.path), sampleRate = SPEECH_RATE, numThreads = 1),
        )
        val likely = FloatArray(((speech.length + Pauses.WINDOW - 1) / Pauses.WINDOW).toInt())
        try {
            var i = 0
            speech.forEachBlock(Pauses.WINDOW) { block ->
                currentCoroutineContext().ensureActive()
                val window = block.copyOf(Pauses.WINDOW)
                for (k in window.indices) window[k] = (window[k] * gain).coerceIn(-1f, 1f)
                likely[i++] = vad.compute(window)
                if (i % 100 == 0) onProgress(i.toFloat() / likely.size)
            }
        } finally {
            vad.release()
        }
        return Pauses.speech(likely)
    }

    private companion object {
        const val PAUSES_SHARE = 0.1f
    }
}
