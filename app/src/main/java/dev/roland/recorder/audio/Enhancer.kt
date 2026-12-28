package dev.roland.recorder.audio

import android.content.Context
import android.net.Uri
import android.util.Log
import dev.roland.recorder.data.Recording
import dev.roland.recorder.data.RecordingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The versions of a recording to choose from. */
enum class Sound(val label: String) {
    Original("Original"),
    /** Improved on the fly by [Quick]. */
    Quick("Quick"),
    /** Made once in the background by [DpdfNet], which takes a while. */
    Best("Best"),
}

data class BestEnded(val id: Long, val failed: Boolean)

/** Makes improved versions of recordings as files. The original file is never changed. */
class Enhancer(private val context: Context, private val recording: () -> StateFlow<RecordingState>) {
    // Quick versions are only needed for sharing and easy to make again. The best ones are kept.
    private val quickDir = File(context.cacheDir, "enhanced")
    private val bestDir = File(context.filesDir, "best")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val quickTurn = Mutex()
    private val bestTurn = Mutex()
    private val jobs = HashMap<Long, Job>()

    private val _working = MutableStateFlow<Map<Long, Float>>(emptyMap())
    /** Which best versions are being made, by recording id, and how far they are from 0 to 1. */
    val working = _working.asStateFlow()

    private val _ended = MutableSharedFlow<BestEnded>(extraBufferCapacity = 64)
    /** Tells when a best version is finished, cancelled or failed. */
    val ended = _ended.asSharedFlow()

    private fun dir(root: File, recording: Recording) = File(root, "${recording.id}-${recording.sizeBytes}")

    /** The finished file, carrying the recording's current name. */
    private fun finished(dir: File, recording: Recording): File? {
        val done = dir.listFiles { f -> f.name.endsWith(RecordingStore.EXT) }?.firstOrNull() ?: return null
        val target = File(dir, recording.name + RecordingStore.EXT)
        return if (done == target || done.renameTo(target)) target else done
    }

    /** The best version, or null if it hasn't been made yet. */
    fun best(recording: Recording): File? = finished(dir(bestDir, recording), recording)

    /** Starts making the best version, unless that is already going on. */
    @Synchronized
    fun makeBest(recording: Recording) {
        if (jobs[recording.id]?.isActive == true) return
        _working.update { it + (recording.id to 0f) }
        jobs[recording.id] = scope.launch {
            val job = currentCoroutineContext()[Job]
            var failed = false
            try {
                bestTurn.withLock {
                    if (best(recording) == null) render(recording, dir(bestDir, recording)) { pcm, work, encoder -> bestSound(recording, pcm, work, encoder) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("Recorder", "Improving the sound failed", e)
                failed = true
            } finally {
                finish(recording.id, job, failed)
            }
        }
    }

    /** Unless it was cancelled and started again meanwhile. */
    @Synchronized
    private fun finish(id: Long, job: Job?, failed: Boolean) {
        if (jobs[id] !== job) return
        jobs.remove(id)
        _working.update { it - id }
        _ended.tryEmit(BestEnded(id, failed))
    }

    @Synchronized
    fun cancelBest(id: Long) {
        jobs.remove(id)?.cancel() ?: return
        _working.update { it - id }
        _ended.tryEmit(BestEnded(id, failed = false))
    }

    @Synchronized
    fun cancelAll() = jobs.keys.toList().forEach(::cancelBest)

    /** Returns the quick version as a file, making it first if needed. */
    suspend fun quick(recording: Recording): File = withContext(Dispatchers.Default) {
        quickTurn.withLock {
            val dir = dir(quickDir, recording)
            finished(dir, recording) ?: render(recording, dir) { pcm, _, encoder -> quickSound(recording.uri, pcm, encoder) }
        }
    }

    /** Decodes the recording, lets [improve] do its work and stores the result in [dir]. */
    private suspend fun render(recording: Recording, dir: File, improve: suspend (pcm: File, work: File, encoder: AacEncoder) -> Unit): File {
        dir.mkdirs()
        val pcm = File(dir, "decoded.pcm")
        val work = File(dir, "work.pcm")
        val adts = File(dir, "encoded.aac")
        val partial = File(dir, "partial.tmp")
        try {
            pcm.outputStream().buffered(1 shl 16).use { out ->
                Decoder.decode(context, recording.uri, recording.durationMs, {}) { samples, n ->
                    val bytes = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until n) bytes.putShort(samples[i])
                    out.write(bytes.array())
                }
            }
            AacEncoder(adts).use { improve(pcm, work, it) }
            partial.outputStream().use { M4a.write(adts, it) }
            val target = File(dir, recording.name + RecordingStore.EXT)
            check(partial.renameTo(target))
            return target
        } finally {
            pcm.delete(); work.delete(); adts.delete(); partial.delete()
        }
    }

    private suspend fun bestSound(recording: Recording, pcm: File, work: File, encoder: AacEncoder) {
        // Half of the cores, because phones have fast and slow ones and the slow ones would hold up the rest.
        val denoisers = List((Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)) { DpdfNet(context.assets) }
        try {
            improve(pcm, work, denoisers, { p -> report(recording.id, p) }, {
                // Recording always goes first, so that it never stutters.
                this.recording().first { it.phase == RecordingState.Phase.Idle }
            }) { samples -> samples { block, n -> encoder.write(block, n) } }
        } finally {
            denoisers.forEach { it.close() }
        }
    }

    private fun report(id: Long, progress: Float) = _working.update { if (id in it) it + (id to progress) else it }

    private suspend fun quickSound(uri: Uri, pcm: File, encoder: AacEncoder) {
        val quick = LiveTrack.primed(context, uri)
        val total = pcm.length() / 2
        val floats = FloatArray(BLOCK)
        val out = ShortArray(BLOCK * 2)
        var used = 0
        var skip = Quick.DELAY
        var written = 0L
        fun improve(count: Int) {
            quick.process(floats, count) { s ->
                if (skip > 0) skip-- else if (written + used < total) out[used++] = (s * 32767f).toInt().toShort()
            }
            encoder.write(out, used)
            written += used
            used = 0
        }
        val bytes = ByteArray(BLOCK * 2)
        pcm.inputStream().use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = readFull(input, bytes) / 2
                if (n == 0) break
                val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                for (i in 0 until n) floats[i] = shorts.get(i) / 32768f
                improve(n)
            }
        }
        floats.fill(0f)
        improve(2 * Quick.DELAY) // Push out what the filter still holds.
    }

    fun forget(recording: Recording) {
        cancelBest(recording.id)
        for (root in listOf(quickDir, bestDir)) root.listFiles { f -> f.name.startsWith("${recording.id}-") }?.forEach { it.deleteRecursively() }
    }

    /** Removes the versions of recordings that were deleted outside the app. */
    fun keepOnly(ids: Set<Long>) {
        for (root in listOf(quickDir, bestDir)) root.listFiles { f -> f.name.substringBefore('-').toLongOrNull() !in ids }?.forEach { it.deleteRecursively() }
    }

    companion object {
        /**
         * Improves the 16-bit samples in [pcm] with the denoisers and evens out the volume. [clean] is a file to work in.
         * [turn] can hold up the work. [output] gets a function that delivers the result in blocks.
         */
        suspend fun improve(
            pcm: File, clean: File, denoisers: List<Denoiser>, onProgress: (Float) -> Unit, turn: suspend () -> Unit = {},
            output: suspend (samples: suspend ((ShortArray, Int) -> Unit) -> Unit) -> Unit,
        ) {
            val before = Loudness()
            RandomAccessFile(pcm, "r").use { input ->
                val total = input.length() / 2
                var written = 0L
                clean.outputStream().use { out ->
                    PieceByPiece(denoisers, turn = turn).run(total, { from, to ->
                        val bytes = ByteArray(((to - from) * 2).toInt())
                        input.seek(from * 2)
                        input.readFully(bytes)
                        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
                    }) { samples ->
                        val bytes = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                        for (s in samples) { before.add(s); bytes.putFloat(s) }
                        out.write(bytes.array())
                        written += samples.size
                        onProgress(written.toFloat() / total)
                    }
                }
            }
            val lufs = before.lufs()
            val after = Loudness()
            Compressor(lufs).let { c -> forEachBlock(clean) { block, n -> for (i in 0 until n) after.add(c.process(block[i])) } }
            val compressor = Compressor(lufs)
            val finish = Finish(after.lufs())
            output { write ->
                val shorts = ShortArray(BLOCK)
                forEachBlock(clean) { block, n ->
                    for (i in 0 until n) shorts[i] = (finish.process(compressor.process(block[i])) * 32767f).toInt().toShort()
                    write(shorts, n)
                }
            }
        }

        private const val BLOCK = 8192

        private suspend fun forEachBlock(file: File, action: (FloatArray, Int) -> Unit) = file.inputStream().use { input ->
            val bytes = ByteArray(BLOCK * 4)
            val block = FloatArray(BLOCK)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = readFull(input, bytes) / 4
                if (n == 0) break
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(block, 0, n)
                action(block, n)
            }
        }

        /** Fills [buffer] unless the stream ends first, so samples are never split in half. */
        private fun readFull(input: InputStream, buffer: ByteArray): Int {
            var filled = 0
            while (filled < buffer.size) {
                val n = input.read(buffer, filled, buffer.size - filled)
                if (n < 0) break
                filled += n
            }
            return filled
        }
    }
}
