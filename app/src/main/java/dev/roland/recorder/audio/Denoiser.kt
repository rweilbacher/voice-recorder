package dev.roland.recorder.audio

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserDpdfNetModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.Closeable

/** Removes everything but speech. The result has the same length and timing as the input. */
interface Denoiser : Closeable {
    fun run(samples: FloatArray): FloatArray
}

/** DPDFNet by Ceva (Apache 2.0), with its standard settings. */
class DpdfNet(assets: AssetManager?, model: String = "dpdfnet2_48khz.onnx") : Denoiser {
    private val net = OfflineSpeechDenoiser(
        assets,
        OfflineSpeechDenoiserConfig(OfflineSpeechDenoiserModelConfig(dpdfnet = OfflineSpeechDenoiserDpdfNetModelConfig(model), numThreads = 1)),
    )

    override fun run(samples: FloatArray): FloatArray = net.run(samples, SAMPLE_RATE).samples
    override fun close() = net.release()
}

/**
 * Cleans a long recording in pieces, one per denoiser at a time, because it doesn't fit in memory and one core is slow.
 * It calls [turn] before each round, which can hold it up while something more important is going on.
 */
class PieceByPiece(private val denoisers: List<Denoiser>, private val piece: Int = 20 * SAMPLE_RATE, private val turn: suspend () -> Unit = {}) {
    /** [read] returns the samples between two positions. [emit] gets the cleaned samples in order. */
    suspend fun run(length: Long, read: (from: Long, to: Long) -> FloatArray, emit: (FloatArray) -> Unit) = coroutineScope {
        var tail = FloatArray(0) // The previous piece runs on a little, to blend into the next one.
        for (batch in (0 until length step piece.toLong()).chunked(denoisers.size)) {
            turn()
            val cleaned = batch.mapIndexed { i, start ->
                val from = (start - WARM_UP).coerceAtLeast(0)
                val end = minOf(start + piece, length)
                val input = read(from, minOf(end + AHEAD, length))
                async(Dispatchers.Default) {
                    val out = denoisers[i].run(input).copyOf(input.size)
                    val first = (start - from).toInt()
                    val last = first + (end - start).toInt()
                    out.copyOfRange(first, last) to out.copyOfRange(last, minOf(last + BLEND, out.size))
                }
            }.awaitAll()
            for ((body, next) in cleaned) {
                for (i in 0 until minOf(tail.size, body.size)) {
                    val share = (i + 1f) / (tail.size + 1)
                    body[i] = tail[i] * (1 - share) + body[i] * share
                }
                emit(body)
                tail = next
            }
        }
    }

    private companion object {
        /** The network needs a moment to get to know the background. */
        const val WARM_UP = 3 * SAMPLE_RATE
        const val AHEAD = SAMPLE_RATE / 5
        const val BLEND = SAMPLE_RATE / 100
    }
}
