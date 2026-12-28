package dev.roland.recorder

import android.app.Application
import dev.roland.recorder.audio.BackgroundSaver
import dev.roland.recorder.audio.Enhancer
import dev.roland.recorder.audio.MicRouter
import dev.roland.recorder.audio.RecorderEngine
import dev.roland.recorder.audio.SoundCheck
import dev.roland.recorder.data.RecordingStore
import dev.roland.recorder.transcribe.Transcriptions

class RecorderApp : Application() {
    val router by lazy { MicRouter(this) }
    val store by lazy { RecordingStore(this) }
    val saver by lazy { BackgroundSaver(this, store) }
    val engine by lazy { RecorderEngine(router, saver) }
    val soundCheck by lazy { SoundCheck(router) }
    val enhancer by lazy { Enhancer(this) { engine.state } }
    val transcriptions by lazy { Transcriptions(this) { engine.state } }
}
