package dev.roland.recorder.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

const val SAMPLE_RATE = 48_000

/**
 * Self-describing AAC frames (ADTS, 48 kHz mono). Recording goes to this format first because, unlike
 * .m4a, a file that was cut off by a crash or empty battery can still be read.
 */
object Adts {
    const val FRAME_SAMPLES = 1024

    fun header(payload: Int): ByteArray {
        val length = payload + 7
        val rateIndex = 3 // 48 kHz
        return byteArrayOf(
            0xFF.toByte(), 0xF1.toByte(),
            ((1 shl 6) or (rateIndex shl 2)).toByte(),
            ((1 shl 6) or (length shr 11)).toByte(),
            (length shr 3).toByte(),
            (((length and 7) shl 5) or 0x1F).toByte(),
            0xFC.toByte(),
        )
    }

    /** Calls [onFrame] for every complete frame. A broken tail is ignored. Returns the frame count. */
    fun read(file: File, onFrame: (data: ByteArray, size: Int, index: Int) -> Unit): Int {
        var count = 0
        DataInputStream(BufferedInputStream(file.inputStream(), 1 shl 16)).use { input ->
            val head = ByteArray(7)
            val payload = ByteArray(8192)
            try {
                while (true) {
                    input.readFully(head)
                    if (head[0] != 0xFF.toByte() || (head[1].toInt() and 0xF0) != 0xF0) break
                    val length = ((head[3].toInt() and 3) shl 11) or ((head[4].toInt() and 0xFF) shl 3) or ((head[5].toInt() and 0xFF) shr 5)
                    val size = length - 7
                    if (size !in 1..payload.size) break
                    input.readFully(payload, 0, size)
                    onFrame(payload, size, count++)
                }
            } catch (_: EOFException) {
            }
        }
        return count
    }
}

/** Encodes 48 kHz mono PCM into an ADTS file. */
class AacEncoder(file: File) : Closeable {
    private val out: OutputStream = BufferedOutputStream(FileOutputStream(file), 1 shl 13)
    private val info = MediaCodec.BufferInfo()
    private var samplesIn = 0L
    private var closed = false
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        start()
    }

    fun write(pcm: ShortArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val index = codec.dequeueInputBuffer(10_000)
            if (index >= 0) {
                val buffer = codec.getInputBuffer(index)!!
                buffer.clear()
                val shorts = buffer.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                val n = minOf(count - offset, shorts.remaining())
                shorts.put(pcm, offset, n)
                codec.queueInputBuffer(index, 0, n * 2, time(), 0)
                offset += n
                samplesIn += n
            }
            drain(false)
        }
    }

    private fun time() = samplesIn * 1_000_000L / SAMPLE_RATE

    private fun drain(untilEnd: Boolean) {
        var idle = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (untilEnd) 10_000 else 0)
            if (index >= 0) {
                idle = 0
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val data = ByteArray(info.size)
                    codec.getOutputBuffer(index)!!.apply { position(info.offset); get(data) }
                    out.write(Adts.header(data.size))
                    out.write(data)
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!untilEnd || ++idle > 200) return
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            var tries = 0
            while (tries++ < 200) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    codec.queueInputBuffer(index, 0, 0, time(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                drain(false)
            }
            drain(true)
        } finally {
            runCatching { codec.stop() }
            codec.release()
            out.close()
        }
    }

    companion object {
        const val BIT_RATE = 128_000
    }
}
