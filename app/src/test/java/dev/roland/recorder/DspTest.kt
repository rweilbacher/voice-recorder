package dev.roland.recorder

import dev.roland.recorder.audio.Compressor
import dev.roland.recorder.audio.Denoiser
import dev.roland.recorder.audio.Enhancer
import dev.roland.recorder.audio.Finish
import dev.roland.recorder.audio.Loudness
import dev.roland.recorder.audio.PieceByPiece
import dev.roland.recorder.audio.Quick
import dev.roland.recorder.audio.SAMPLE_RATE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

class DspTest {
    private val rate = SAMPLE_RATE

    private object Unchanged : Denoiser {
        override fun run(samples: FloatArray) = samples.copyOf()
        override fun close() {}
    }

    private fun tone(seconds: Int, level: (Int) -> Double) = FloatArray(rate * seconds) { (level(it) * sin(2 * PI * 997 * it / rate)).toFloat() }
    private fun lufs(x: FloatArray) = Loudness().apply { x.forEach(::add) }.lufs()

    private fun improve(x: FloatArray): FloatArray = runBlocking {
        val pcm = File.createTempFile("input", ".pcm")
        val work = File.createTempFile("work", ".pcm")
        val out = ArrayList<Float>(x.size)
        pcm.writeBytes(ByteBuffer.allocate(x.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { x.forEach { putShort((it * 32767).toInt().toShort()) } }.array())
        Enhancer.improve(pcm, work, List(3) { Unchanged }, {}) { samples -> samples { block, n -> for (i in 0 until n) out += block[i] / 32767f } }
        pcm.delete(); work.delete()
        out.toFloatArray()
    }

    @Test fun `loudness matches the standard`() {
        // The standard says that a full-scale 997 Hz tone in one channel measures -3.01 LUFS.
        assertEquals(-3.01, lufs(tone(5) { 1.0 })!!, 0.05)
        assertEquals(-23.01, lufs(tone(5) { 0.1 })!!, 0.05)
        // Pauses don't count.
        assertEquals(-23.0, lufs(tone(20) { if (it / rate < 10) 0.1 else 0.0 })!!, 0.2)
        assertNull(lufs(FloatArray(rate * 2)))
    }

    @Test fun `pieces fit together without gaps`() = runBlocking {
        val x = tone(11) { 0.5 }
        for (piece in listOf(rate, rate * 4, rate * 11, rate * 20)) for (workers in 1..3) {
            val out = ArrayList<Float>()
            PieceByPiece(List(workers) { Unchanged }, piece).run(x.size.toLong(), { a, b -> x.copyOfRange(a.toInt(), b.toInt()) }) { out += it.toList() }
            assertArrayEquals(x, out.toFloatArray(), 1e-6f)
        }
    }

    @Test fun `quiet and loud takes end up equally loud and never clip`() {
        for (level in listOf(0.01, 0.1, 0.9)) {
            val y = improve(tone(30) { level })
            assertEquals(rate * 30, y.size)
            assertEquals(-16.0, lufs(y)!!, 0.3)
            assertTrue(y.all { abs(it) < 1f })
        }
    }

    @Test fun `soft parts come closer to loud ones`() {
        // Short bursts like syllables, the first half 9.5 dB softer than the second.
        val y = improve(tone(20) { (if (it / rate < 10) 0.1 else 0.3) * sin(PI * 4 * it / rate).pow(8) })
        val soft = lufs(y.copyOfRange(0, rate * 9))!!
        val loud = lufs(y.copyOfRange(rate * 11, rate * 20))!!
        assertTrue("$soft $loud", loud - soft in 0.0..7.5)
    }

    @Test fun `silence and very short recordings are fine`() {
        assertTrue(improve(FloatArray(rate * 2)).all { it == 0f })
        assertEquals(1000, improve(FloatArray(1000) { 0.1f }).size)
        assertEquals(0, improve(FloatArray(0)).size)
        assertEquals(1f, Compressor(null).process(0.05f) / 0.05f, 1e-6f)
        assertTrue(abs(Finish(-60.0).process(-1f)) < 1f)
    }

    /** Short bursts like syllables for the first half of every two seconds, over constant hiss. */
    private fun noisySpeech(level: Double, hiss: Double): FloatArray {
        val random = Random(1)
        return FloatArray(rate * 20) {
            val voice = if (it / rate % 2 == 0) level * sin(PI * 4 * it / rate).pow(8) * sin(2 * PI * 440 * it / rate) else 0.0
            (voice + hiss * random.nextGaussian()).toFloat()
        }
    }

    private fun quick(x: FloatArray, blocks: Int = 4096): FloatArray {
        val quick = Quick().apply { prime(x.copyOf(minOf(x.size, rate * 10))) }
        val out = ArrayList<Float>(x.size)
        for (start in x.indices step blocks) x.copyOfRange(start, minOf(start + blocks, x.size)).let { b -> quick.process(b, b.size) { out += it } }
        quick.process(FloatArray(Quick.DELAY * 2), Quick.DELAY * 2) { out += it }
        return out.subList(Quick.DELAY, Quick.DELAY + x.size).toFloatArray()
    }

    private fun db(x: FloatArray, from: Double, to: Double) =
        10 * log10(x.copyOfRange((from * rate).toInt(), (to * rate).toInt()).map { it.toDouble() * it }.average() + 1e-12)

    @Test fun `quick makes speech stand out from hiss right from the start`() {
        val x = noisySpeech(0.2, 0.002)
        val y = quick(x)
        for (second in listOf(0, 10)) {
            val before = db(x, second + 0.1, second + 0.9) - db(x, second + 1.2, second + 1.9)
            val after = db(y, second + 0.1, second + 0.9) - db(y, second + 1.2, second + 1.9)
            assertTrue("$before $after", after - before > 6)
        }
    }

    @Test fun `quick makes quiet and loud takes equally loud and never clips`() {
        val takes = listOf(0.02, 0.2, 0.95).map { quick(noisySpeech(it, it / 300)) }
        val levels = takes.map { lufs(it)!! }
        assertTrue("$levels", levels.max() - levels.min() < 3 && levels.all { it in -20.0..-13.0 })
        assertTrue(takes.all { y -> y.all { abs(it) < 1f } })
    }

    @Test fun `quick stays in time and doesn't depend on the block size`() {
        val click = FloatArray(rate * 4).also { it[rate * 2] = 0.9f }
        assertEquals(rate * 2.0, quick(click).let { y -> y.indices.maxBy { abs(y[it]) } }.toDouble(), 2.0)
        val x = noisySpeech(0.2, 0.002)
        assertArrayEquals(quick(x, 1000), quick(x, 4096), 1e-6f)
        assertTrue(quick(FloatArray(rate)).all { it == 0f })
        assertEquals(100, quick(FloatArray(100) { 0.1f }).size)
    }
}
