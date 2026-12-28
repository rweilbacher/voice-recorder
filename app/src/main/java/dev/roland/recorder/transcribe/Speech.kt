package dev.roland.recorder.transcribe

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Speech models expect this rate. */
const val SPEECH_RATE = 16_000

/** Turns 48 kHz samples into 16 kHz ones. The low-pass filter keeps high tones from folding back as noise. */
class Downsampler(private val emit: (Float) -> Unit) {
    private val taps = FloatArray(TAPS) { i ->
        val x = i - TAPS / 2
        val cutoff = 7_600.0 / 48_000 * 2
        val ideal = if (x == 0) cutoff else sin(PI * cutoff * x) / (PI * x)
        (ideal * (0.42 - 0.5 * cos(2 * PI * i / (TAPS - 1)) + 0.08 * cos(4 * PI * i / (TAPS - 1)))).toFloat()
    }
    private val history = FloatArray(TAPS)
    private var at = 0
    private var phase = 0

    fun add(sample: Float) {
        history[at] = sample
        at = (at + 1) % TAPS
        if (++phase < 3) return
        phase = 0
        var sum = 0f
        for (i in 0 until TAPS) sum += taps[i] * history[(at + i) % TAPS]
        emit(sum)
    }

    private companion object {
        const val TAPS = 95
    }
}

/** A recording as 16 kHz samples in a file, because an hour of sound doesn't fit in the app's memory. */
class SpeechFile(private val file: File) : Closeable {
    private val input = RandomAccessFile(file, "r")
    val length = input.length() / 2

    /** Average level from 0 to 1. */
    val level: Float by lazy {
        var sum = 0.0
        forEachBlock(1 shl 14) { block -> for (s in block) sum += s * s }
        if (length == 0L) 0f else sqrt(sum / length).toFloat()
    }

    fun read(from: Long, to: Long): FloatArray {
        val start = from.coerceIn(0, length)
        val bytes = ByteArray(((to.coerceIn(start, length) - start) * 2).toInt())
        input.seek(start * 2)
        input.readFully(bytes)
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
    }

    inline fun forEachBlock(size: Int, action: (FloatArray) -> Unit) {
        var at = 0L
        while (at < length) {
            action(read(at, at + size))
            at += size
        }
    }

    override fun close() = input.close()

    /** Writes samples in the form that [SpeechFile] reads. */
    class Writer(file: File) : Closeable {
        private val out = file.outputStream().buffered(1 shl 16)
        private val downsampler = Downsampler { s ->
            val v = (s * 32768f).toInt().coerceIn(-32768, 32767)
            out.write(v)
            out.write(v shr 8)
        }

        fun add48k(samples: ShortArray, count: Int) {
            for (i in 0 until count) downsampler.add(samples[i] / 32768f)
        }

        override fun close() = out.close()
    }
}
