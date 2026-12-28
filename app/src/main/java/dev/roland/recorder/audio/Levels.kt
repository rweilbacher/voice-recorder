package dev.roland.recorder.audio

import kotlin.math.abs
import kotlin.math.log10

/** The most recent loudness bars, newest last, each from 0 (silent) to 1 (full scale). */
class Levels(private val size: Int = 64) {
    private val bars = ArrayDeque<Float>()

    fun add(level: Float): List<Float> {
        bars.addLast(level)
        while (bars.size > size) bars.removeFirst()
        return bars.toList()
    }

    companion object {
        fun peak(pcm: ShortArray, count: Int, from: Int = 0): Int {
            var peak = 0
            for (i in from until from + count) peak = maxOf(peak, abs(pcm[i].toInt()))
            return peak
        }

        fun db(peak: Int): Float = if (peak <= 0) -96f else 20f * log10(peak / 32768f)

        fun bar(peak: Int): Float = ((db(peak) + 55f) / 55f).coerceIn(0f, 1f)
    }
}
