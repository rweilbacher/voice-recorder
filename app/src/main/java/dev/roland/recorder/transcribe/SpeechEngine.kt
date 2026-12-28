package dev.roland.recorder.transcribe

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.Closeable
import java.io.File

/** A loaded speech model. */
interface SpeechEngine : Closeable {
    /** The longest piece it should get, in samples. */
    val longest: Long

    fun read(speech: SpeechFile, piece: Piece): Reading

    /** [complete] is false if the model seems to have left something out, so that smaller pieces are worth a try. */
    data class Reading(val text: String, val complete: Boolean)
}

/** NVIDIA's Parakeet, run by sherpa-onnx. */
class ParakeetEngine(model: File, threads: Int = 4) : SpeechEngine {
    // Much shorter pieces would lose the context that helps with single words.
    override val longest = 12L * SPEECH_RATE

    private val recognizer = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    File(model, "encoder.int8.onnx").path, File(model, "decoder.int8.onnx").path, File(model, "joiner.int8.onnx").path,
                ),
                tokens = File(model, "tokens.txt").path, modelType = "nemo_transducer", numThreads = threads,
            ),
        ),
    )

    override fun read(speech: SpeechFile, piece: Piece): SpeechEngine.Reading {
        val stream = recognizer.createStream()
        try {
            // Without silence around it, the model tends to drop the first or last word.
            stream.acceptWaveform(FloatArray(LEAD) + speech.read(piece.sound.start, piece.sound.end) + FloatArray(LEAD * 3), SPEECH_RATE)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            val heard = result.timestamps.map { piece.sound.start - LEAD + (it * SPEECH_RATE).toLong() }
            return SpeechEngine.Reading(result.text, !Pieces.skipsSpeech(piece, heard))
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()

    private companion object {
        const val LEAD = SPEECH_RATE / 10
    }
}

/** Cohere Transcribe 2 Nano, run by transcribe.cpp. The native part is in native/cohere.c. */
class CohereEngine(model: File, threads: Int = 4) : SpeechEngine {
    // It sticks to one language per piece more than Parakeet does, so the pieces are shorter.
    override val longest = 6L * SPEECH_RATE

    private var handle = load(model.path, threads)

    override fun read(speech: SpeechFile, piece: Piece): SpeechEngine.Reading {
        val text = run(handle, speech.read(piece.sound.start, piece.sound.end))?.toString(Charsets.UTF_8)
        return SpeechEngine.Reading(text.orEmpty(), text != null && !Pieces.tooShort(piece, text))
    }

    override fun close() {
        if (handle != 0L) close(handle)
        handle = 0
    }

    private companion object {
        init { System.loadLibrary("cohere") }

        @JvmStatic external fun load(path: String, threads: Int): Long
        @JvmStatic external fun run(handle: Long, sound: FloatArray): ByteArray?
        @JvmStatic external fun close(handle: Long)
    }
}
