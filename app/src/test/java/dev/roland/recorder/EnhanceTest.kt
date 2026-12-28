package dev.roland.recorder

import dev.roland.recorder.audio.DpdfNet
import dev.roland.recorder.audio.Enhancer
import dev.roland.recorder.audio.Quick
import dev.roland.recorder.audio.SAMPLE_RATE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Improves real recordings on a computer. Skipped unless SOUND_SAMPLES is set, a folder of raw 48 kHz mono 16-bit files (*.raw).
 * Each result is written next to its sample as .best and .quick. The desktop version of sherpa-onnx's library must be on java.library.path.
 */
class EnhanceTest {
    @Test fun improvesSamples() = runBlocking {
        val samples = System.getenv("SOUND_SAMPLES")
        assumeTrue(samples != null)
        val denoisers = List(4) { DpdfNet(null, "src/main/assets/dpdfnet2_48khz.onnx") }
        for (file in File(samples!!).listFiles { f -> f.extension == "raw" }!!.sorted()) {
            val work = File.createTempFile("work", ".pcm")
            val result = File(file.path.removeSuffix("raw") + "best")
            val started = System.currentTimeMillis()
            result.outputStream().buffered().use { out ->
                Enhancer.improve(file, work, denoisers, {}) { samples ->
                    samples { block, n -> out.write(ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN).apply { for (i in 0 until n) putShort(block[i]) }.array()) }
                }
            }
            println("${file.name}: ${System.currentTimeMillis() - started} ms for ${file.length() / 96} ms of sound")
            assertEquals(file.length(), result.length())
            work.delete()
        }
        denoisers.forEach { it.close() }
    }

    @Test fun improvesSamplesQuickly() {
        val samples = System.getenv("SOUND_SAMPLES")
        assumeTrue(samples != null)
        for (file in File(samples!!).listFiles { f -> f.extension == "raw" }!!.sorted()) {
            val shorts = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val x = FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
            val started = System.currentTimeMillis()
            val out = ByteBuffer.allocate(x.size * 2 + 4 * Quick.DELAY).order(ByteOrder.LITTLE_ENDIAN)
            val quick = Quick().apply { prime(x.copyOf(minOf(x.size, 10 * SAMPLE_RATE))) }
            quick.process(x + FloatArray(2 * Quick.DELAY), x.size + 2 * Quick.DELAY) { out.putShort((it * 32767).toInt().toShort()) }
            println("${file.name}: ${System.currentTimeMillis() - started} ms for ${x.size / 48} ms of sound")
            File(file.path.removeSuffix("raw") + "quick").writeBytes(out.array().copyOfRange(2 * Quick.DELAY, 2 * Quick.DELAY + x.size * 2))
        }
    }
}
