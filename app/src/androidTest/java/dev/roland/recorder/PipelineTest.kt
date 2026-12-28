package dev.roland.recorder

import android.Manifest
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.roland.recorder.audio.AacEncoder
import dev.roland.recorder.audio.M4a
import dev.roland.recorder.audio.Mic
import dev.roland.recorder.audio.RecordingState.Phase
import dev.roland.recorder.audio.SAMPLE_RATE
import dev.roland.recorder.audio.SoundCheckState
import dev.roland.recorder.data.Recording
import kotlinx.coroutines.Dispatchers
import dev.roland.recorder.audio.Decoder
import dev.roland.recorder.audio.Player
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.sin

/** Runs the real recording, encoding and file code on a device. */
@RunWith(AndroidJUnit4::class)
class PipelineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as RecorderApp
    private val store = app.store

    @Before fun prepare() {
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        store.list().forEach(store::delete)
    }

    private fun tone(file: File, seconds: Int) = AacEncoder(file).use { encoder ->
        val pcm = ShortArray(SAMPLE_RATE / 10)
        repeat(seconds * 10) { block ->
            for (i in pcm.indices) pcm[i] = (8000 * sin(2 * PI * 440 * (block * pcm.size + i) / SAMPLE_RATE)).toInt().toShort()
            encoder.write(pcm, pcm.size)
        }
    }

    private fun save(name: String, seconds: Int = 2): Recording {
        val adts = File(app.cacheDir, "test.aac")
        tone(adts, seconds)
        val uri = store.save(name) { M4a.write(adts, FileOutputStream(it)) }
        return store.list().first { it.uri.lastPathSegment == uri.lastPathSegment }
    }

    @Test fun recordsPausesAndSaves() = runBlocking {
        withTimeout(120_000) {
            app.engine.start(Mic.Phone)
            app.engine.state.first { it.elapsedMs >= 2000 }
            app.engine.togglePause()
            app.engine.state.first { it.phase == Phase.Paused }
            val before = app.engine.state.value.elapsedMs
            delay(1500)
            assertEquals(before, app.engine.state.value.elapsedMs)
            app.engine.togglePause()
            app.engine.state.first { it.elapsedMs >= before + 1000 }
            app.engine.stop()
            app.engine.state.first { it.phase == Phase.Idle }
            app.saver.saves.first { list -> list.isNotEmpty() && list.all { it.savedId != null } }
            val item = store.list().single()
            assertTrue(item.name, item.name.matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}-\d{2}""")))
            assertTrue("${item.durationMs}", item.durationMs in 2800..6000)
        }
    }

    @Test fun renamesAndNumbersConflicts() {
        val a = save("2026-01-05 09-07")
        val b = save("2026-01-05 09-07")
        assertEquals("2026-01-05 09-07 (1)", b.name)
        assertEquals("2026-01-05 Band", store.rename(a, "2026-01-05 Band"))
        assertEquals("2026-01-05 Band (1)", store.rename(b, "2026-01-05 Band"))
        assertEquals(setOf("2026-01-05 Band", "2026-01-05 Band (1)"), store.list().map { it.name }.toSet())
        app.contentResolver.openInputStream(b.uri)!!.use { assertTrue(it.readBytes().size > 1000) }
        store.delete(a)
        assertEquals(1, store.list().size)
    }

    private fun checkVersion(item: Recording, file: File) {
        assertEquals("${item.name}.m4a", file.name)
        val extractor = MediaExtractor().apply { setDataSource(file.path) }
        val length = extractor.getTrackFormat(0).getLong(MediaFormat.KEY_DURATION) / 1000
        extractor.release()
        assertTrue("${item.durationMs} $length", kotlin.math.abs(length - item.durationMs) < 150)
    }

    @Test fun makesTheQuickVersion() = runBlocking<Unit> {
        val item = save("2026-01-05 Tone", 4)
        // Sharing and saving a copy can ask for it at the same time.
        val (file, other) = List(2) { async { app.enhancer.quick(item) } }.awaitAll()
        assertEquals(file, other)
        checkVersion(item, file)
        // It can be shared with other apps.
        androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", file)
    }

    @Test fun makesAndKeepsTheBestVersion() = runBlocking<Unit> {
        val item = save("2026-01-05 Tone", 2)
        app.enhancer.makeBest(item)
        app.enhancer.makeBest(item)
        app.enhancer.working.first { item.id !in it }
        checkVersion(item, app.enhancer.best(item)!!)
        assertEquals("2026-01-05 Band", store.rename(item, "2026-01-05 Band"))
        val file = app.enhancer.best(store.get(item.id))!!
        assertEquals("2026-01-05 Band.m4a", file.name)
        androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        app.enhancer.keepOnly(setOf(item.id))
        assertTrue(file.exists())
        app.enhancer.keepOnly(emptySet())
        assertTrue(!file.exists())
    }

    @Test fun cancelsTheBestVersion() = runBlocking<Unit> {
        val item = save("2026-01-05 Tone", 4)
        app.enhancer.makeBest(item)
        app.enhancer.cancelBest(item.id)
        assertTrue(app.enhancer.working.value.isEmpty())
        assertEquals(null, app.enhancer.best(item))
    }

    @Test fun decodesFromTheMiddle() = runBlocking<Unit> {
        val item = save("2026-01-05 Tone", 4)
        suspend fun length(from: Long, limit: Int = Int.MAX_VALUE): Int {
            var count = 0
            Decoder.decode(app, item.uri, item.durationMs, {}, from, limit) { _, n -> count += n }
            return count
        }
        val all = length(0)
        assertTrue("$all", kotlin.math.abs(all - 4 * SAMPLE_RATE) < 4096)
        assertEquals(all - 2 * SAMPLE_RATE, length(2000), 2)
        assertTrue(length(0, SAMPLE_RATE) in SAMPLE_RATE..SAMPLE_RATE + 8192)
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) = assertTrue("$expected $actual", kotlin.math.abs(expected - actual) <= tolerance)

    @Test fun playsTheQuickVersionLive() = runBlocking<Unit>(Dispatchers.Main) {
        val item = save("2026-01-05 Tone", 5)
        val player = Player(app, this) { throw AssertionError("Playback failed") }
        player.load(item.uri, quick = true, positionMs = 1000, play = true)
        assertTrue(kotlin.math.abs(player.state.value.durationMs - 5000) < 150)
        withTimeout(60_000) { player.state.first { it.positionMs > 1500 } }
        player.pause()
        val paused = player.state.value.positionMs
        delay(300)
        assertEquals(paused, player.state.value.positionMs)
        player.seek(4000)
        player.play()
        player.seek(4200)
        assertTrue(player.state.value.playing)
        withTimeout(60_000) { player.state.first { !it.playing } } // It reaches the end.
        assertEquals(0L, player.state.value.positionMs)
        player.play()
        withTimeout(60_000) { player.state.first { it.positionMs in 100..3000 } }
        player.close()
    }

    @Test fun recoversARecordingThatWasCutOff() = runBlocking {
        val file = File(File(app.filesDir, "in-progress").apply { mkdirs() }, "1767600420000.aac")
        tone(file, 3)
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 50) }
        app.engine.recover()
        withTimeout(60_000) { app.saver.saves.first { list -> list.any { it.key == 1767600420000 && it.savedId != null } } }
        assertTrue(store.list().single().durationMs > 2800)
        assertTrue(!file.exists())
    }

    @Test fun renamesWhileSavingAndKeepsTheOrder() = runBlocking {
        val long = File(app.saver.workDir, "1767600480000.aac").also { tone(it, 60) }
        val next = File(app.saver.workDir, "1767600540000.aac").also { tone(it, 2) }
        app.saver.save(long, 60_000) {}
        app.saver.save(next, 2_000) {}
        assertEquals(2, app.saver.saves.value.count { it.savedId == null && it.key in setOf(1767600480000, 1767600540000) })
        assertTrue(app.saver.rename(1767600480000, "2026-01-05 First"))
        assertTrue(app.saver.rename(1767600540000, "2026-01-05 First"))
        withTimeout(100_000) { app.saver.saves.first { list -> list.all { it.savedId != null } } }
        assertTrue(!app.saver.rename(1767600480000, "Too late"))
        val id = app.saver.saves.value.first { it.key == 1767600480000 }.savedId!!
        assertEquals("2026-01-05 First", store.get(id).name)
        assertEquals(setOf("2026-01-05 First", "2026-01-05 First (1)"), store.list().map { it.name }.toSet())
        assertTrue(app.saver.workDir.list()!!.isEmpty())
    }

    @Test fun savesAnHourQuickly() {
        val minute = File(app.cacheDir, "minute.aac").also { tone(it, 20) }.readBytes()
        val adts = File(app.cacheDir, "hour.aac")
        adts.outputStream().buffered().use { out -> repeat(180) { out.write(minute) } }
        val start = System.nanoTime()
        val uri = store.save("2026-01-05 Hour") { M4a.write(adts, FileOutputStream(it)) }
        val took = (System.nanoTime() - start) / 1_000_000
        android.util.Log.i("SavingSpeed", "$took ms")
        adts.delete()
        val item = store.get(uri.lastPathSegment!!.toLong())
        assertTrue("${item.durationMs}", item.durationMs in 3_590_000..3_620_000)
        assertTrue("$took ms", took < 60_000)
        // The very end must be readable too.
        val extractor = MediaExtractor().apply { setDataSource(app, uri, null); selectTrack(0); seekTo(3_590_000_000, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
        assertTrue(extractor.sampleTime > 3_580_000_000)
        extractor.release()
    }

    @Test fun soundCheckPlaysBackAndSavesNothing() = runBlocking {
        withTimeout(120_000) {
            app.soundCheck.press(Mic.Phone)
            app.soundCheck.state.first { it.levels.size > 20 }
            app.soundCheck.release()
            app.soundCheck.state.first { it.phase == SoundCheckState.Phase.Playing }
            val end = app.soundCheck.state.first { it.phase == SoundCheckState.Phase.Idle }
            assertTrue(end.message != null)
            assertTrue(store.list().isEmpty())
        }
    }
}
