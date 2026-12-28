package dev.roland.recorder

import dev.roland.recorder.audio.Adts
import dev.roland.recorder.audio.M4a
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

class M4aTest {
    /** Reads the index back and checks that every chunk offset leads to the right frame. */
    @Test fun `index points at the sound`() {
        for (count in listOf(1, 46, 47, 48, 500)) {
            val frames = List(count) { i -> ByteArray(100 + i % 37) { (i + it).toByte() } }
            val adts = File.createTempFile("test", ".aac")
            adts.outputStream().use { out -> frames.forEach { out.write(Adts.header(it.size)); out.write(it) }; out.write(Adts.header(50)) }
            val bytes = ByteArrayOutputStream().also { assertEquals(count * 1024 / 48L, M4a.write(adts, it)) }.toByteArray()
            adts.delete()
            val buffer = ByteBuffer.wrap(bytes)
            fun find(type: String) = String(bytes, Charsets.ISO_8859_1).indexOf(type)
            assertEquals(count, buffer.getInt(find("stsz") + 12))
            val chunks = buffer.getInt(find("stco") + 8)
            assertEquals((count + 46) / 47, chunks)
            for (c in 0 until chunks) {
                val offset = buffer.getInt(find("stco") + 12 + 4 * c)
                val frame = frames[c * 47]
                assertArrayEquals(frame, bytes.copyOfRange(offset, offset + frame.size))
            }
            assertEquals(frames.sumOf { it.size } + 8, buffer.getInt(find("mdat") - 4))
            assertEquals(bytes.size, find("mdat") + 4 + frames.sumOf { it.size })
        }
    }
}
