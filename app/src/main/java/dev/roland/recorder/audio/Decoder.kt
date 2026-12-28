package dev.roland.recorder.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder

object Decoder {
    /**
     * Calls [onSamples] with the first channel in 48 kHz pieces. The array is reused between calls.
     * It starts at [fromMs] and stops after [limit] samples or a few more.
     */
    suspend fun decode(
        context: Context, uri: Uri, durationMs: Long, onProgress: (Float) -> Unit, fromMs: Long = 0, limit: Int = Int.MAX_VALUE,
        onSamples: suspend (ShortArray, Int) -> Unit,
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            extractor.selectTrack(track)
            if (fromMs > 0) extractor.seekTo(fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val format = extractor.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            var channels = 1
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var passed = 0L
            var samples = ShortArray(4096)
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(5_000)
                    if (index >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 5_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = decoder.outputFormat
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    check(f.getInteger(MediaFormat.KEY_SAMPLE_RATE) == SAMPLE_RATE) { "Unexpected sample rate" }
                    check(!f.containsKey(MediaFormat.KEY_PCM_ENCODING) || f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
                } else if (index >= 0) {
                    val shorts = decoder.getOutputBuffer(index)!!.apply { position(info.offset); limit(info.offset + info.size) }
                        .order(ByteOrder.nativeOrder()).asShortBuffer()
                    val n = shorts.remaining() / channels
                    if (samples.size < n) samples = ShortArray(n)
                    // After a jump, the first piece usually begins a little too early.
                    val skip = ((fromMs * 1000 - info.presentationTimeUs) * SAMPLE_RATE / 1_000_000).coerceIn(0, n.toLong()).toInt()
                    for (i in skip until n) samples[i - skip] = shorts.get(i * channels)
                    if (n > skip) onSamples(samples, n - skip)
                    passed += n - skip
                    if (durationMs > 0) onProgress((info.presentationTimeUs / 1000f / durationMs).coerceIn(0f, 1f))
                    decoder.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || passed >= limit) return
                }
            }
        } finally {
            codec?.release()
            extractor.release()
        }
    }
}
