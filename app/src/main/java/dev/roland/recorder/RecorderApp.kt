package dev.roland.recorder

import android.app.Application
import dev.roland.recorder.audio.BackgroundSaver
import dev.roland.recorder.audio.Enhancer
import dev.roland.recorder.audio.MicRouter
import dev.roland.recorder.audio.RecorderEngine
import dev.roland.recorder.audio.RecordingState
import dev.roland.recorder.audio.SoundCheck
import dev.roland.recorder.data.RecordingStore
import dev.roland.recorder.transcribe.Transcript
import dev.roland.recorder.transcribe.Transcriptions
import dev.roland.recorder.update.NightlyCheck
import dev.roland.recorder.update.Updater
import kotlinx.coroutines.flow.combine

class RecorderApp : Application() {
    val router by lazy { MicRouter(this) }
    val store by lazy { RecordingStore(this) }
    val saver by lazy { BackgroundSaver(this, store) }
    val engine by lazy { RecorderEngine(router, saver) }
    val soundCheck by lazy { SoundCheck(router) }
    val enhancer by lazy { Enhancer(this) { engine.state } }
    val transcriptions by lazy { Transcriptions(this) { engine.state } }
    val updater by lazy {
        // Installing an update closes the app, which would cut these off.
        val busy = combine(engine.state, saver.saves, transcriptions.states, enhancer.working) { recording, saves, transcripts, improving ->
            recording.phase != RecordingState.Phase.Idle || saves.any { it.savedId == null } ||
                transcripts.values.any { it is Transcript.Working } || improving.isNotEmpty()
        }
        Updater(this, busy)
    }

    override fun onCreate() {
        super.onCreate()
        NightlyCheck.scheduleIfMissing(this)
    }
}
