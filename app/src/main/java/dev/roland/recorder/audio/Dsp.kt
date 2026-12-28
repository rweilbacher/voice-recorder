package dev.roland.recorder.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tanh

internal class Biquad(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
}

/** Measures loudness in LUFS as in ITU-R BS.1770, for 48 kHz mono. Pauses don't count. */
class Loudness {
    private val shelf = Biquad(1.53512485958697, -2.69169618940638, 1.19839281085285, -1.69065929318241, 0.73248077421585)
    private val highPass = Biquad(1.0, -2.0, 1.0, -1.99004745483398, 0.99007225036621)
    private val steps = ArrayDeque<Double>()
    private var blocks = DoubleArray(256)
    private var count = 0
    private var sum = 0.0
    private var filled = 0

    fun add(x: Float) {
        val y = highPass.process(shelf.process(x.toDouble()))
        sum += y * y
        if (++filled < STEP) return
        steps += sum / STEP
        sum = 0.0
        filled = 0
        if (steps.size < 4) return // A block is 400 ms long and starts every 100 ms.
        if (count == blocks.size) blocks = blocks.copyOf(count * 2)
        blocks[count++] = steps.average()
        steps.removeFirst()
    }

    /** Null if there is only silence. */
    fun lufs(): Double? {
        val heard = blocks.take(count).filter { db(it) > -70 }
        if (heard.isEmpty()) return null
        val gate = db(heard.average()) - 10
        return db(heard.filter { db(it) > gate }.average())
    }

    private fun db(power: Double) = -0.691 + 10 * log10(power + 1e-20)

    private companion object {
        const val STEP = SAMPLE_RATE / 10
    }
}

/** Gentle 2.5:1 compression above -20 dBFS, which evens out loud and soft moments. */
internal class Squeeze {
    private var envelope = 0f

    fun process(s: Float): Float {
        val a = abs(s)
        envelope += (a - envelope) * (if (a > envelope) ATTACK else RELEASE)
        return if (envelope > THRESHOLD) s * (envelope / THRESHOLD).pow(-0.6f) else s
    }

    private companion object {
        val ATTACK = 1 - exp(-1.0 / (0.005 * SAMPLE_RATE)).toFloat()
        val RELEASE = 1 - exp(-1.0 / (0.15 * SAMPLE_RATE)).toFloat()
        const val THRESHOLD = 0.1f
    }
}

/** Brings a recording to -20 LUFS and evens it out. [lufs] is the loudness of the whole recording. */
class Compressor(lufs: Double?) {
    private val lift = boost(lufs, -20.0)
    private val squeeze = Squeeze()

    fun process(x: Float) = squeeze.process(x * lift)
}

/** Rounds off peaks so nothing clips. */
internal fun soften(s: Float): Float {
    val a = abs(s)
    return if (a <= KNEE) s else (if (s < 0) -1 else 1) * (KNEE + (CEILING - KNEE) * tanh((a - KNEE) / (CEILING - KNEE)))
}

private const val KNEE = 0.75f
private const val CEILING = 0.97f

/** Sets the final loudness to -16 LUFS, which is usual for podcasts. */
class Finish(lufs: Double?) {
    private val gain = boost(lufs, -16.0)

    fun process(x: Float) = soften(x * gain)
}

// Never boosts near-silence without limit.
private fun boost(lufs: Double?, target: Double) = if (lufs == null) 1f else 10.0.pow((target - lufs).coerceIn(-24.0, 24.0) / 20).toFloat()
