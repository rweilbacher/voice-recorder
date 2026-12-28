package dev.roland.recorder

import dev.roland.recorder.transcribe.LocalTranscriber
import dev.roland.recorder.transcribe.ModelStore
import dev.roland.recorder.transcribe.SpeechFile
import dev.roland.recorder.transcribe.SpeechModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs the real speech model on a computer. Skipped unless these are set:
 * SPEECH_MODEL_ROOT, a folder that receives the model on the first run, and
 * SPEECH_SAMPLES, a folder of raw 48 kHz mono 16-bit files (*.raw). Each transcript is written next to its sample as .txt.
 * SPEECH_MODEL picks the model, Cohere or Parakeet.
 * The desktop versions of sherpa-onnx's library and of libcohere.so (see native/build.sh) must be on java.library.path.
 */
class TranscriberTest {
    @Test fun transcribesSamples() = runBlocking {
        val root = System.getenv("SPEECH_MODEL_ROOT")
        val samples = System.getenv("SPEECH_SAMPLES")
        assumeTrue(root != null && samples != null)
        val model = SpeechModel.valueOf(System.getenv("SPEECH_MODEL") ?: "Cohere")
        val models = ModelStore(File(root!!))
        var shown = -1
        models.install(model) { p -> (p * 10).toInt().let { if (it != shown) { shown = it; println("Model ${it * 10}%") } } }
        val transcriber = LocalTranscriber({ models.open(model) }, File("src/main/assets/silero_vad.onnx"))
        val files = File(samples!!).listFiles { f -> f.extension == "raw" }!!.sorted()
        assertTrue(files.isNotEmpty())
        for (file in files) {
            val shorts = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val sound = File.createTempFile("speech", ".pcm")
            SpeechFile.Writer(sound).use { w -> ShortArray(shorts.remaining()).also { shorts.get(it) }.let { w.add48k(it, it.size) } }
            var last = 0f
            val started = System.currentTimeMillis()
            val text = SpeechFile(sound).use { s -> transcriber.transcribe(s) { assertTrue(it in last..1f); last = it } }
            println("${file.name}: ${System.currentTimeMillis() - started} ms")
            File(file.path.removeSuffix("raw") + "txt").writeText(text)
            sound.delete()
        }
    }
}
