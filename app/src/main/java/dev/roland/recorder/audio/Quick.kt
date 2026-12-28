package dev.roland.recorder.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Improves sound while it plays: lowers steady background noise and evens out the volume.
 * It learns the noise and the volume of the speech as it goes. [prime] gives it a head start.
 */
class Quick {
    private val lowCut = highPass(80.0)
    private val noise = NoiseFloor()
    private val squeeze = Squeeze()
    private val fft = Fft(SIZE)
    private val window = FloatArray(SIZE) { sin(PI * (it + 0.5) / SIZE).toFloat() }
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    private val power = FloatArray(BINS)
    private val gains = FloatArray(BINS)
    private val previous = FloatArray(BINS)
    private val history = FloatArray(SIZE)
    private val overlap = FloatArray(SIZE)
    private var filled = 0

    /** Level of the speech after noise reduction, in dB. */
    private var speech = -20f
    private var lift = 1f

    /** Listens to the start of a recording before it is played. */
    fun prime(x: FloatArray) {
        if (x.size < SIZE) return
        val cut = highPass(80.0)
        val y = FloatArray(x.size) { cut.process(x[it].toDouble()).toFloat() }
        for (start in 0..y.size - SIZE step HOP) {
            transform(y, start)
            noise.add(power)
        }
        // The noise is known now, so the level of the speech can be measured without it.
        val levels = ArrayList<Float>()
        process(x, x.size, measured = levels::add) {}
        levels.sort()
        speech = levels[(levels.size * 0.85).toInt()].coerceAtLeast(QUIETEST)
        lift = wantedLift()
        restart()
    }

    /** Drops the sound that is still inside, before playing from another position. What was learned stays. */
    fun restart() {
        history.fill(0f)
        overlap.fill(0f)
        filled = 0
    }

    /** [x] holds samples from -1 to 1. Calls [emit] once per sample, in order but [DELAY] samples late. */
    fun process(x: FloatArray, count: Int, emit: (Float) -> Unit) = process(x, count, null, emit)

    private fun process(x: FloatArray, count: Int, measured: ((Float) -> Unit)?, emit: (Float) -> Unit) {
        for (i in 0 until count) {
            history[HOP + filled++] = lowCut.process(x[i].toDouble()).toFloat()
            if (filled < HOP) continue
            reduce()
            follow(measured)
            val target = wantedLift()
            for (j in 0 until HOP) {
                lift += (target - lift) * GLIDE
                emit(soften(squeeze.process(overlap[j] * lift) * MAKEUP))
            }
            System.arraycopy(overlap, HOP, overlap, 0, HOP)
            overlap.fill(0f, HOP, SIZE)
            System.arraycopy(history, HOP, history, 0, HOP)
            filled = 0
        }
    }

    private fun transform(x: FloatArray, start: Int) {
        for (i in 0 until SIZE) { re[i] = x[start + i] * window[i]; im[i] = 0f }
        fft.forward(re, im)
        for (k in 0 until BINS) power[k] = re[k] * re[k] + im[k] * im[k]
    }

    private fun reduce() {
        transform(history, 0)
        noise.add(power)
        for (k in 0 until BINS) {
            // Wiener filter with a smoothed signal-to-noise estimate, which avoids watery artefacts.
            val post = power[k] / (noise.level(k) * 1.4f + 1e-12f)
            val prior = 0.94f * previous[k] + 0.06f * max(post - 1, 0f)
            val g = prior / (1 + prior)
            previous[k] = g * g * post
            gains[k] = max(g, FLOOR)
        }
        for (k in 0 until BINS) {
            val g = (gains[max(0, k - 1)] + 2 * gains[k] + gains[min(BINS - 1, k + 1)]) / 4
            re[k] *= g; im[k] *= g
            if (k in 1 until SIZE / 2) { re[SIZE - k] *= g; im[SIZE - k] *= g }
        }
        fft.inverse(re, im)
        for (i in 0 until SIZE) overlap[i] += re[i] * window[i]
    }

    /** Follows the speech slowly when someone moves away from the phone or closer. Pauses hardly count. */
    private fun follow(measured: ((Float) -> Unit)?) {
        var energy = 0f
        for (j in 0 until HOP) energy += overlap[j] * overlap[j]
        val level = 10 * log10(energy / HOP + 1e-12f)
        measured?.invoke(level)
        if (level > speech - 12) speech += (level + 3 - speech) * SPEED
        else if (level > speech - 30) speech -= DRIFT
        speech = speech.coerceAtLeast(QUIETEST)
    }

    private fun wantedLift() = 10f.pow((-17 - speech).coerceIn(-24f, 24f) / 20)

    companion object {
        const val DELAY = HOP
        private const val FLOOR = 0.158f // Lowers noise by up to 16 dB. More would sound unnatural.
        private const val MAKEUP = 2.3f
        private const val QUIETEST = -60f
        private const val SPEED = HOP / (3f * SAMPLE_RATE)
        private const val DRIFT = 1f * HOP / SAMPLE_RATE
        private const val GLIDE = 1f / (0.05f * SAMPLE_RATE)
    }
}

/** Finds the steady background noise per frequency: the lowest level within the last second and a half. */
private class NoiseFloor {
    private val smooth = FloatArray(BINS)
    private val current = FloatArray(BINS) { Float.MAX_VALUE }
    private val parts = Array(PARTS) { FloatArray(BINS) { Float.MAX_VALUE } }
    private val lowest = FloatArray(BINS) { Float.MAX_VALUE }
    private var part = 0
    private var frames = 0
    private var started = false

    fun add(power: FloatArray) {
        for (k in 0 until BINS) {
            smooth[k] = if (started) 0.8f * smooth[k] + 0.2f * power[k] else power[k]
            current[k] = min(current[k], smooth[k])
            lowest[k] = min(lowest[k], current[k])
        }
        started = true
        if (++frames < PART) return
        frames = 0
        current.copyInto(parts[part])
        part = (part + 1) % PARTS
        for (k in 0 until BINS) {
            lowest[k] = parts.minOf { it[k] }
            current[k] = smooth[k]
        }
    }

    /** The lowest moments of a noise lie below its average, hence the factor. */
    fun level(k: Int) = (lowest[max(0, k - 1)] + lowest[k] + lowest[min(BINS - 1, k + 1)]) / 3 * 1.9f

    private companion object {
        const val PARTS = 6
        const val PART = 24
    }
}

private const val SIZE = 1024
private const val HOP = SIZE / 2
private const val BINS = SIZE / 2 + 1

private fun highPass(hz: Double): Biquad {
    val w = 2 * PI * hz / SAMPLE_RATE
    val alpha = sin(w) / (2 * 0.707)
    val c = cos(w)
    val a0 = 1 + alpha
    return Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
}
