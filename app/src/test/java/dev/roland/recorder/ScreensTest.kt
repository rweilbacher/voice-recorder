package dev.roland.recorder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.roland.recorder.audio.Mic
import dev.roland.recorder.audio.PlayerState
import dev.roland.recorder.audio.RecordingState
import dev.roland.recorder.audio.Sound
import dev.roland.recorder.audio.SoundCheckState
import dev.roland.recorder.data.Recording
import dev.roland.recorder.transcribe.SpeechModel
import dev.roland.recorder.transcribe.Transcript
import dev.roland.recorder.transcribe.TranscriptKey
import dev.roland.recorder.ui.RecorderScreen
import dev.roland.recorder.ui.RecorderTheme
import dev.roland.recorder.ui.UiActions
import dev.roland.recorder.ui.UiState
import dev.roland.recorder.update.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.sin

/** Renders the main screens to build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h891dp-420dpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val today = LocalDate.now()
    private val bars = List(64) { abs(sin(it * .5f) * sin(it * .13f)) }
    private val items = listOf("$today 14-05" to 74_000L, "$today Song idea chorus" to 41_000L, "${today.minusDays(1)} Interview Mara" to 1_874_000L, "${today.minusDays(1)} 18-40" to 12_000L, "${today.minusDays(1)} 18-40 (1)" to 4_000_000L)
        .mapIndexed { i, (n, d) -> Recording(i + 1L, Uri.EMPTY, n, d, 1, 1) }
    private val base = UiState(items, mic = MicChoice(Mic.Bluetooth, "Pixel Buds Pro"))

    private fun show(state: UiState, actions: UiActions = object : UiActions {}) =
        rule.setContent { RecorderTheme { RecorderScreen(state, actions) } }

    private fun shot(name: String) {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        File("build/screens").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun saved() {
        show(base.copy(open = OpenRecording(1, justSaved = true), playback = PlayerState(true, 30_000, 74_000)))
        shot("saved")
    }

    @Test fun saving() {
        val item = items[0].copy(id = -5, saving = true)
        rule.mainClock.autoAdvance = false // The spinner never stops.
        show(base.copy(items = listOf(item) + items.drop(1), open = OpenRecording(-5, justSaved = true)))
        rule.mainClock.advanceTimeBy(1000)
        shot("saving")
    }

    private val cohere = TranscriptKey(1, SpeechModel.Cohere)
    private val parakeet = TranscriptKey(1, SpeechModel.Parakeet)
    private val transcript = "Heute habe ich mit Thomas über das neue Projekt gesprochen, and we agreed to start in January. I still have to call the Finanzamt before that, weil die Unterlagen noch fehlen.\n\nThe other thing is the budget. Ich glaube, wir geben zu viel für Software aus, so let's look at that on Tuesday. Remind me to bring the Nebenkostenabrechnung as well, und die Rechnung für das Fahrrad."

    @Test fun transcript() {
        show(base.copy(open = OpenRecording(1), playback = PlayerState(false, 0, 74_000), transcripts = mapOf(cohere to Transcript.Done(transcript))))
        shot("transcript")
    }

    @Test @Config(qualifiers = "+night") fun transcribing() {
        show(base.copy(open = OpenRecording(1), transcripts = mapOf(cohere to Transcript.Working(Transcript.Step.Model, .42f))))
        shot("transcribing")
    }

    @Test @Config(qualifiers = "w340dp-h640dp") fun failedTranscript() {
        show(base.copy(open = OpenRecording(1), transcripts = mapOf(cohere to Transcript.Failed("The download stopped. Try again to continue it."))))
        shot("failed")
    }

    @Test fun switchesBetweenTheModels() {
        val used = ArrayList<SpeechModel>()
        // A transcript from the old version of the app shows up although the other model is the usual one.
        show(base.copy(open = OpenRecording(1), transcripts = mapOf(parakeet to Transcript.Done("Alter Text"))), object : UiActions {
            override fun transcribe(item: Recording, model: SpeechModel) { used += model }
        })
        rule.onNodeWithText("Alter Text").assertExists()
        rule.onNodeWithText("Cohere").performClick()
        rule.onNodeWithText("Alter Text").assertDoesNotExist()
        rule.onNodeWithText("Transcribe").performClick()
        assertEquals(listOf(SpeechModel.Cohere), used)
        shot("not-transcribed")
        rule.onNodeWithText("Parakeet").performClick()
        rule.onNodeWithText("Alter Text").assertExists()
    }

    @Test fun asksBeforeTheDownload() {
        var started = 0
        show(base.copy(open = OpenRecording(1), readyModels = setOf(SpeechModel.Parakeet)), object : UiActions {
            override fun transcribe(item: Recording, model: SpeechModel) { started++ }
        })
        rule.onNodeWithText("Transcribe").performClick()
        rule.onNodeWithText("Download the Cohere model?").assertExists()
        assertEquals(0, started)
        rule.onNodeWithText("Download").performClick()
        assertEquals(1, started)
    }

    @Test @Config(qualifiers = "+night") fun night() {
        show(base.copy(open = OpenRecording(1, Sound.Best, Sound.Quick), improving = mapOf(1L to 0.4f), soundCheck = SoundCheckState(SoundCheckState.Phase.Listening, bars)))
        shot("night")
    }

    @Test fun choosesTheSound() {
        val picked = ArrayList<Sound>()
        show(base.copy(open = OpenRecording(1, Sound.Quick), playback = PlayerState(false, 30_000, 74_000)), object : UiActions {
            override fun chooseSound(item: Recording, sound: Sound) { picked += sound }
        })
        rule.onNodeWithText("Save this version as a copy").assertExists()
        rule.onNodeWithText("Best").performClick()
        rule.onNodeWithText("Original").performClick()
        assertEquals(listOf(Sound.Best, Sound.Original), picked)
        shot("quick")
    }

    @Test @Config(qualifiers = "w340dp-h640dp") fun makesTheBestVersion() {
        var cancelled = 0
        show(base.copy(open = OpenRecording(1, Sound.Best, Sound.Quick), improving = mapOf(1L to 0.4f), playback = PlayerState(true, 30_000, 74_000)), object : UiActions {
            override fun cancelBest(item: Recording) { cancelled++ }
        })
        rule.onNodeWithText("Save this version as a copy").assertDoesNotExist()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(1, cancelled)
        shot("best")
    }

    @Test fun findsTheUpdateButton() {
        var updates = 0
        show(base.copy(update = UpdateState("0.8")), object : UiActions { override fun update() { updates++ } })
        rule.onNodeWithText("Update now").assertDoesNotExist()
        rule.onNodeWithContentDescription("App update").performClick()
        rule.onNodeWithText("Update now").performClick()
        assertEquals(1, updates)
        shot("update")
    }

    @Test @Config(qualifiers = "w340dp-h640dp") fun offersANewVersion() {
        show(base.copy(update = UpdateState("0.8", "0.9")))
        rule.onNodeWithText("Update now").assertExists()
        shot("update-available")
    }

    @Test @Config(qualifiers = "+night") fun downloadsTheUpdate() {
        show(base.copy(update = UpdateState("0.8", "0.9", UpdateState.Step.Downloading, .42f)))
        rule.onNodeWithText("Update now").assertDoesNotExist()
        shot("updating")
    }

    @Test fun recording() {
        show(base.copy(recording = RecordingState(RecordingState.Phase.Recording, 754_000, bars, Mic.Bluetooth)))
        shot("recording")
    }

    @Test @Config(qualifiers = "w340dp-h640dp") fun smallAndEmpty() {
        show(UiState(emptyList(), soundCheck = SoundCheckState(message = "Hold until you see the level move")))
        shot("small")
    }
}
