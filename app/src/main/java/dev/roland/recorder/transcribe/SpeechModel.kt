package dev.roland.recorder.transcribe

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** The speech models to choose from. The first one is the default. */
enum class SpeechModel(val title: String, val downloadMegabytes: Int, internal val folder: String, internal val source: Source) {
    /** Cohere Transcribe 2 Nano (Apache 2.0), converted by the author of transcribe.cpp. */
    Cohere(
        "Cohere", 530, "cohere-2-nano",
        Source(
            "https://huggingface.co/handy-computer/cohere-transcribe-2.0-nano-gguf/resolve/main/cohere-transcribe-2.0-nano-Q8_0.gguf",
            size = 527_797_280, spaceNeeded = 700_000_000, installedSize = 527_797_280, archive = false,
            checksums = mapOf("model.gguf" to "2afb16bce03e75f2c25aefc3dbc0eaba8734a98a6ddb3bba50147d6b6fcbcd89"),
        ),
    ) {
        override fun open(dir: File) = CohereEngine(File(dir, "model.gguf"))
    },

    /** NVIDIA Parakeet TDT 0.6B v3 (CC BY 4.0), converted by the sherpa-onnx project. */
    Parakeet(
        "Parakeet", 490, "parakeet-v3",
        Source(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
            size = 488_140_948, spaceNeeded = 1_300_000_000, installedSize = 671_648_144, archive = true,
            checksums = mapOf(
                "encoder.int8.onnx" to "d3b34b1c10a55f1346d8d7d9ab20e162ecda65dc128c3eb46cc80580d5e126ec",
                "encoder.int8.weights" to "20ae5418d9d0a91e0ebe711d1c308dc01b63995aa7e46da42ab2b4e53106e98f",
                "decoder.int8.onnx" to "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5",
                "joiner.int8.onnx" to "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98",
                "tokens.txt" to "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
            ),
        ),
    ) {
        override fun open(dir: File) = ParakeetEngine(dir)
    };

    abstract fun open(dir: File): SpeechEngine

    /** Where a model comes from and which files it consists of, with their SHA-256 checksums. */
    class Source(val address: String, val size: Long, val spaceNeeded: Long, val installedSize: Long, val archive: Boolean, val checksums: Map<String, String>)
}

/** The models are too big to ship inside the app, so each is downloaded once and then works offline. */
class ModelStore(private val root: File) {
    private fun dir(model: SpeechModel) = File(root, model.folder)

    fun isReady(model: SpeechModel) = dir(model).isDirectory

    fun open(model: SpeechModel) = model.open(dir(model))

    /** Downloads and checks the model. An interrupted download continues where it stopped. */
    suspend fun install(model: SpeechModel, onProgress: (Float) -> Unit) {
        if (isReady(model)) return
        val source = model.source
        root.mkdirs()
        val download = File(root, "${model.folder}.download")
        if (root.usableSpace + download.length() < source.spaceNeeded) throw NoSpaceException(source.spaceNeeded)
        val share = if (source.archive) 0.8f else 0.95f
        download(source, download) { onProgress(it * share) }
        val unpacked = File(root, "${model.folder}.unpacking")
        try {
            unpacked.deleteRecursively()
            unpacked.mkdirs()
            val report = { p: Float -> onProgress(share + p * (1 - share)) }
            if (source.archive) unpack(source, download, unpacked, report) else {
                val (name, expected) = source.checksums.entries.single()
                download.inputStream().use { copy(it, null, name, expected) { n -> report(n.toFloat() / source.size) } }
                if (!download.renameTo(File(unpacked, name))) throw IOException("Could not store the speech model")
            }
            if (!unpacked.renameTo(dir(model))) throw IOException("Could not store the speech model")
        } catch (e: IOException) {
            download.delete() // It may be damaged, so the next try starts over.
            throw e
        } finally {
            unpacked.deleteRecursively()
        }
        download.delete()
    }

    private suspend fun download(source: SpeechModel.Source, target: File, onProgress: (Float) -> Unit) {
        if (target.length() > source.size) target.delete()
        if (target.length() == source.size) return
        val have = target.length()
        val connection = URL(source.address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            if (have > 0) connection.setRequestProperty("Range", "bytes=$have-")
            val resuming = when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_PARTIAL -> true
                HttpURLConnection.HTTP_OK -> false
                else -> throw IOException("The download server answered $code")
            }
            var done = if (resuming) have else 0L
            FileOutputStream(target, resuming).use { out ->
                val buffer = ByteArray(1 shl 16)
                connection.inputStream.use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        onProgress((done.toFloat() / source.size).coerceAtMost(1f))
                    }
                }
            }
            if (done != source.size) throw IOException("The download stopped early")
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun unpack(source: SpeechModel.Source, archive: File, into: File, onProgress: (Float) -> Unit) {
        val missing = source.checksums.toMutableMap()
        var written = 0L
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered(1 shl 16)).buffered(1 shl 16)).use { tar ->
            while (missing.isNotEmpty()) {
                val entry = tar.nextEntry ?: break
                val name = entry.name.substringAfterLast('/')
                val expected = missing.remove(name) ?: continue
                val before = written
                File(into, name).outputStream().use { out ->
                    copy(tar, out, name, expected) { n ->
                        written = before + n
                        onProgress((written.toFloat() / source.installedSize).coerceAtMost(1f))
                    }
                }
            }
        }
        if (missing.isNotEmpty()) throw IOException("The download is incomplete")
    }

    /** Reads all of [from], into [to] if given, and compares the checksum. */
    private suspend fun copy(from: InputStream, to: OutputStream?, name: String, expected: String, onProgress: (Long) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 16)
        var done = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = from.read(buffer)
            if (n < 0) break
            to?.write(buffer, 0, n)
            digest.update(buffer, 0, n)
            done += n
            onProgress(done)
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != expected) throw IOException("$name is damaged")
    }

    class NoSpaceException(val needed: Long) : IOException("Not enough free space")
}
