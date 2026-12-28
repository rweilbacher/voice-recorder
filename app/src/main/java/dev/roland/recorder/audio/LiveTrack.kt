package dev.roland.recorder.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Improves a recording with [Quick] while it plays, so there is nothing to wait for. */
internal class LiveTrack private constructor(
    private val context: Context, private val uri: Uri, override val durationMs: Long, private val quick: Quick,
    private val attributes: AudioAttributes, private val scope: CoroutineScope, private val onEnd: () -> Unit, private val onProblem: () -> Unit,
) : Track {
    private var job: Job? = null
    private var output: AudioTrack? = null
    private var startedAt = 0L

    override val positionMs: Long
        get() = (startedAt + (output?.playbackHeadPosition ?: 0) * 1000L / SAMPLE_RATE).coerceAtMost(durationMs)

    override fun play() {
        if (output != null) return
        val before = job
        val speaker = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(FORMAT).setBufferSizeInBytes(BUFFER * 2).build()
        output = speaker
        val from = startedAt
        job = scope.launch {
            try {
                withContext(Dispatchers.Default) {
                    before?.join() // It may still be using the filter.
                    speaker.play()
                    playFrom(from, speaker)
                }
                startedAt = durationMs
                output = null
                onEnd()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("Recorder", "Playback failed", e)
                onProblem()
            } finally {
                speaker.release()
            }
        }
    }

    private suspend fun playFrom(fromMs: Long, speaker: AudioTrack) {
        val lead = minOf(fromMs, LEAD_MS)
        var skip = lead.toInt() * SAMPLE_RATE / 1000 + Quick.DELAY
        var written = 0
        val block = ShortArray(1 shl 14)
        var used = 0
        var floats = FloatArray(0)
        quick.restart()
        suspend fun improve(x: FloatArray, count: Int) {
            quick.process(x, count) { s -> if (skip > 0) skip-- else block[used++] = (s * 32767f).toInt().toShort() }
            speaker.writeAll(block, used)
            written += used
            used = 0
        }
        Decoder.decode(context, uri, durationMs, {}, fromMs - lead) { samples, n ->
            if (floats.size < n) floats = FloatArray(n)
            for (at in 0 until n step PIECE) {
                val count = minOf(PIECE, n - at)
                for (i in 0 until count) floats[i] = samples[at + i] / 32768f
                improve(floats, count)
            }
        }
        improve(FloatArray(2 * Quick.DELAY), 2 * Quick.DELAY)
        // The speaker only starts once its buffer is full, so silence pushes out the end.
        val silence = ShortArray(SAMPLE_RATE / 100)
        while (speaker.playbackHeadPosition < written) {
            speaker.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING)
            delay(10)
        }
    }

    /** Waits without blocking, so that pausing takes effect at once. */
    private suspend fun AudioTrack.writeAll(samples: ShortArray, count: Int) {
        var at = 0
        while (at < count) {
            val n = write(samples, at, count - at, AudioTrack.WRITE_NON_BLOCKING)
            check(n >= 0) { "The speaker reported error $n" }
            at += n
            if (at < count) delay(20)
        }
    }

    override fun pause() {
        startedAt = positionMs
        output?.pause()
        output = null
        job?.cancel()
    }

    override fun seek(positionMs: Long) {
        val playing = output != null && job?.isActive == true
        pause()
        startedAt = positionMs
        if (playing) play()
    }

    override fun release() = pause()

    companion object {
        private const val BUFFER = SAMPLE_RATE * 4 / 10
        private const val PIECE = 8192
        /** Playing starts a little earlier in silence, because the decoder and the filter need a moment to settle. */
        private const val LEAD_MS = 200L
        private const val PRIME_SECONDS = 10
        private val FORMAT = AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()

        suspend fun open(context: Context, uri: Uri, attributes: AudioAttributes, scope: CoroutineScope, onEnd: () -> Unit, onProblem: () -> Unit): LiveTrack {
            val (length, quick) = withContext(Dispatchers.Default) { length(context, uri) to primed(context, uri) }
            return LiveTrack(context, uri, length, quick, attributes, scope, onEnd, onProblem)
        }

        /** A filter that already knows the start of the recording. */
        suspend fun primed(context: Context, uri: Uri): Quick {
            val start = FloatArray(PRIME_SECONDS * SAMPLE_RATE)
            var count = 0
            Decoder.decode(context, uri, 0, {}, limit = start.size) { samples, n ->
                for (i in 0 until minOf(n, start.size - count)) start[count++] = samples[i] / 32768f
            }
            return Quick().apply { prime(start.copyOf(count)) }
        }

        private fun length(context: Context, uri: Uri): Long {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                return retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
            } finally {
                retriever.release()
            }
        }
    }
}
