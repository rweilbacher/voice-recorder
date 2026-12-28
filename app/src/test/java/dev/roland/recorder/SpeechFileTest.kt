package dev.roland.recorder

import dev.roland.recorder.transcribe.SpeechFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class SpeechFileTest {
    /** Records a tone at 48 kHz and returns its level after conversion. Half scale in means about 0.35. */
    private fun level(hz: Double): Float {
        val file = File.createTempFile("tone", ".pcm")
        try {
            SpeechFile.Writer(file).use { w -> w.add48k(ShortArray(96_000) { (sin(2 * PI * hz * it / 48_000) * 16384).toInt().toShort() }, 96_000) }
            return SpeechFile(file).use { assertEquals(32_000, it.length); it.level }
        } finally {
            file.delete()
        }
    }

    @Test fun keepsVoiceAndRemovesWhatWouldFoldBack() {
        assertEquals(0.354f, level(300.0), 0.01f)
        assertEquals(0.354f, level(3000.0), 0.01f)
        assertEquals(0.354f, level(6500.0), 0.02f)
        assertTrue(level(9500.0) < 0.002f)
        assertTrue(level(15_000.0) < 0.002f)
    }
}
