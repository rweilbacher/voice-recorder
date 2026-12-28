package dev.roland.recorder.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** In-place radix-2 FFT for a fixed power-of-two size. */
class Fft(private val n: Int) {
    private val cosine = FloatArray(n / 2) { cos(2 * PI * it / n).toFloat() }
    private val sine = FloatArray(n / 2) { sin(2 * PI * it / n).toFloat() }
    private val reversed = IntArray(n).also { r ->
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) r[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun forward(re: FloatArray, im: FloatArray) = transform(re, im)

    fun inverse(re: FloatArray, im: FloatArray) {
        transform(im, re)
        for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }

    private fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until n) {
            val j = reversed[i]
            if (j > i) {
                val a = re[i]; re[i] = re[j]; re[j] = a
                val b = im[i]; im[i] = im[j]; im[j] = b
            }
        }
        var half = 1
        while (half < n) {
            val step = n / (half * 2)
            var start = 0
            while (start < n) {
                var k = 0
                for (i in start until start + half) {
                    val j = i + half
                    val c = cosine[k]
                    val s = sine[k]
                    val tr = re[j] * c + im[j] * s
                    val ti = im[j] * c - re[j] * s
                    re[j] = re[i] - tr; im[j] = im[i] - ti
                    re[i] += tr; im[i] += ti
                    k += step
                }
                start += half * 2
            }
            half *= 2
        }
    }
}
