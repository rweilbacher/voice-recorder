package dev.roland.recorder.audio

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream

/**
 * Writes an ADTS file as .m4a in one straight pass. Android's MediaMuxer does the same job, but it hands over
 * every 21 ms frame to another thread, which makes long recordings slow to save.
 */
object M4a {
    private const val FRAMES_PER_CHUNK = 47 // About one second.

    /** Returns the duration in milliseconds. */
    fun write(adts: File, output: OutputStream): Long {
        var sizes = IntArray(4096)
        val frames = Adts.read(adts) { _, size, index ->
            if (index == sizes.size) sizes = sizes.copyOf(index * 2)
            sizes[index] = size
        }
        check(frames > 0) { "Nothing was recorded" }
        val sound = (0 until frames).sumOf { sizes[it].toLong() }
        check(sound < 0xFFFF_0000L) { "The recording is too long for one file" }

        val type = box("ftyp") { writeBytes("M4A "); writeInt(0); writeBytes("M4A mp42isom") }
        // The index comes first and points past itself, so its size has to be known before it's written.
        val index = movie(sizes, frames, 0).size
        val out = output.buffered(1 shl 20)
        out.write(type)
        out.write(movie(sizes, frames, type.size + index + 8L))
        DataOutputStream(out).apply { writeInt((sound + 8).toInt()); writeBytes("mdat"); flush() }
        Adts.read(adts) { data, size, i -> if (i < frames) out.write(data, 0, size) }
        out.flush()
        return frames * Adts.FRAME_SAMPLES * 1000L / SAMPLE_RATE
    }

    private fun movie(sizes: IntArray, frames: Int, start: Long): ByteArray {
        val samples = frames.toLong() * Adts.FRAME_SAMPLES
        val millis = samples * 1000 / SAMPLE_RATE
        val chunks = (frames + FRAMES_PER_CHUNK - 1) / FRAMES_PER_CHUNK
        return box("moov") {
            write(full("mvhd") {
                writeInt(0); writeInt(0); writeInt(1000); writeInt(millis.toInt())
                writeInt(0x10000); writeShort(0x100); write(ByteArray(10)); matrix(); write(ByteArray(24)); writeInt(2)
            })
            write(box("trak") {
                write(full("tkhd", 3) {
                    writeInt(0); writeInt(0); writeInt(1); writeInt(0); writeInt(millis.toInt()); write(ByteArray(8))
                    writeShort(0); writeShort(0); writeShort(0x100); writeShort(0); matrix(); writeInt(0); writeInt(0)
                })
                write(box("mdia") {
                    write(full("mdhd") {
                        writeInt(0); writeInt(0); writeInt(SAMPLE_RATE); writeInt(samples.toInt()); writeShort(0x55C4); writeShort(0)
                    })
                    write(full("hdlr") { writeInt(0); writeBytes("soun"); write(ByteArray(12)); writeBytes("Sound\u0000") })
                    write(box("minf") {
                        write(full("smhd") { writeInt(0) })
                        write(box("dinf") { write(full("dref") { writeInt(1); write(full("url ", 1) {}) }) })
                        write(box("stbl") {
                            write(full("stsd") { writeInt(1); write(soundFormat()) })
                            write(full("stts") { writeInt(1); writeInt(frames); writeInt(Adts.FRAME_SAMPLES) })
                            write(full("stsc") {
                                val rest = frames % FRAMES_PER_CHUNK
                                val runs = buildList {
                                    if (frames >= FRAMES_PER_CHUNK) add(1 to FRAMES_PER_CHUNK)
                                    if (rest > 0) add(chunks to rest)
                                }
                                writeInt(runs.size)
                                for ((first, count) in runs) { writeInt(first); writeInt(count); writeInt(1) }
                            })
                            write(full("stsz") { writeInt(0); writeInt(frames); for (i in 0 until frames) writeInt(sizes[i]) })
                            write(full("stco") {
                                writeInt(chunks)
                                var offset = start
                                for (i in 0 until frames) {
                                    if (i % FRAMES_PER_CHUNK == 0) writeInt(offset.toInt())
                                    offset += sizes[i]
                                }
                            })
                        })
                    })
                })
            })
        }
    }

    private fun soundFormat() = box("mp4a") {
        write(ByteArray(6)); writeShort(1); write(ByteArray(8))
        writeShort(1); writeShort(16); writeInt(0); writeInt(SAMPLE_RATE shl 16)
        write(full("esds") {
            writeByte(3); writeByte(25); writeShort(1); writeByte(0)
            writeByte(4); writeByte(17); writeByte(0x40); writeByte(0x15); write(ByteArray(3))
            writeInt(AacEncoder.BIT_RATE); writeInt(AacEncoder.BIT_RATE)
            writeByte(5); writeByte(2); writeByte(0x11); writeByte(0x88) // AAC-LC, 48 kHz, mono
            writeByte(6); writeByte(1); writeByte(2)
        })
    }

    private fun DataOutputStream.matrix() {
        for (v in intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)) writeInt(v)
    }

    private fun full(type: String, flags: Int = 0, content: DataOutputStream.() -> Unit) = box(type) { writeInt(flags); content() }

    private fun box(type: String, content: DataOutputStream.() -> Unit): ByteArray {
        val body = ByteArrayOutputStream()
        DataOutputStream(body).content()
        return ByteArrayOutputStream(body.size() + 8).also {
            DataOutputStream(it).apply { writeInt(body.size() + 8); writeBytes(type) }
            body.writeTo(it)
        }.toByteArray()
    }
}
