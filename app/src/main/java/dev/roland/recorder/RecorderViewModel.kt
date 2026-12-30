package dev.roland.recorder

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.roland.recorder.audio.Mic
import dev.roland.recorder.audio.Player
import dev.roland.recorder.audio.RecordingState
import dev.roland.recorder.audio.Save
import dev.roland.recorder.audio.Sound
import dev.roland.recorder.data.Recording
import dev.roland.recorder.transcribe.SpeechModel
import dev.roland.recorder.transcribe.Transcript
import dev.roland.recorder.transcribe.TranscriptKey
import dev.roland.recorder.update.UpdateState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class MicChoice(val mic: Mic = Mic.Phone, val bluetoothName: String? = null)

/** The recording that is open in the list. */
data class OpenRecording(
    val id: Long,
    /** The chosen version, which is played and shared. */
    val sound: Sound = Sound.Original,
    /** The version that plays. It only differs while the best one is still being made. */
    val heard: Sound = sound,
    val justSaved: Boolean = false,
)

data class ShareRequest(val uri: Uri, val mimeType: String, val toDrive: Boolean)

data class TextRequest(val title: String, val text: String, val toClaude: Boolean)

class RecorderViewModel(app: Application) : AndroidViewModel(app) {
    private val recorder = app as RecorderApp
    private val store = recorder.store
    private val engine = recorder.engine
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val wantedMic = MutableStateFlow(Mic.valueOf(prefs.getString("mic", null) ?: Mic.Phone.name))
    val mic = combine(wantedMic, recorder.router.bluetoothName, ::choose)
        .stateIn(viewModelScope, SharingStarted.Eagerly, choose(wantedMic.value, recorder.router.bluetoothName.value))

    val recording = engine.state
    val soundCheck = recorder.soundCheck.state
    private val player = Player(app, viewModelScope) { _messages.trySend("Couldn't play this recording") }
    val playback = player.state

    private val _items = MutableStateFlow<List<Recording>?>(null)
    val items = _items.asStateFlow()
    private val _open = MutableStateFlow<OpenRecording?>(null)
    val open = _open.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()
    private val _shares = Channel<ShareRequest>(Channel.BUFFERED)
    val shares = _shares.receiveAsFlow()

    private val _texts = Channel<TextRequest>(Channel.BUFFERED)
    val texts = _texts.receiveAsFlow()

    /** Which best versions are being made, by recording id, and how far they are from 0 to 1. */
    val improving = recorder.enhancer.working
    val transcripts = recorder.transcriptions.states
    val readyModels = recorder.transcriptions.readyModels
    private val _speechModel = MutableStateFlow(SpeechModel.entries.firstOrNull { it.name == prefs.getString("speechModel", null) } ?: SpeechModel.entries.first())
    /** The model that new transcriptions use. */
    val speechModel = _speechModel.asStateFlow()

    val update = recorder.updater.state
    val updateRequests = recorder.updater.requests

    private var loadJob: Job? = null

    private var stored: List<Recording>? = null
    private val reloading = Mutex()
    private var openNext: Long? = null
    private val announced = HashSet<Long>()
    private val settled = HashSet<Long>()

    init {
        viewModelScope.launch { engine.messages.collect(_messages::send) }
        viewModelScope.launch { recorder.saver.saves.collect(::showSaves) }
        viewModelScope.launch {
            recorder.enhancer.ended.collect { (id, failed) ->
                bestEnded(id)
                if (failed) _messages.send("Couldn't make the best version")
            }
        }
        engine.recover()
    }

    private fun choose(wanted: Mic, bluetooth: String?) = MicChoice(if (bluetooth == null) Mic.Phone else wanted, bluetooth)

    fun refresh() {
        viewModelScope.launch { reload() }
        recorder.updater.checkIfOverdue()
    }

    fun update() = recorder.updater.update()

    private suspend fun reload() = reloading.withLock {
        var saves: List<Save>
        do {
            saves = recorder.saver.saves.value
            stored = withContext(Dispatchers.IO) { store.list() }.also { list -> forgetMissing(list) }
            // If a save finished meanwhile, look again, so that no recording is ever missing or listed twice.
        } while (saves != recorder.saver.saves.value)
        publish(saves)
    }

    /** Recordings can also be deleted in other apps. */
    private suspend fun forgetMissing(list: List<Recording>) = withContext(Dispatchers.IO) {
        val ids = list.mapTo(HashSet()) { it.id }
        recorder.enhancer.keepOnly(ids)
        val old = prefs.all.keys.filter { it.startsWith("sound-") && it.removePrefix("sound-").toLongOrNull() !in ids }
        if (old.isNotEmpty()) prefs.edit().apply { old.forEach(::remove) }.apply()
    }

    private suspend fun showSaves(saves: List<Save>) {
        // A recording that just stopped opens at once, ready to be renamed.
        saves.filter { it.savedId == null && announced.add(it.key) }.forEach { openNext = -it.key }
        // Not "publish first": the finished recording must take over from its placeholder in a single step.
        if (saves.any { it.savedId != null && settled.add(it.key) }) reload() else publish(saves)
    }

    /** Lists recordings that are still being saved above the stored ones, and keeps the open one open. */
    private fun publish(saves: List<Save>) {
        val temporaryIds = saves.filter { it.savedId != null }.associate { it.savedId to -it.key }
        val list = saves.filter { it.savedId == null }.sortedByDescending { it.key }.map {
            Recording(-it.key, Uri.EMPTY, it.name, it.durationMs, 0, it.key / 1000, saving = true)
        } + (stored ?: return).map { it.copy(temporaryId = temporaryIds[it.id]) }
        _items.value = list
        list.firstOrNull { it.hasId(openNext) }?.let {
            openNext = null
            return show(it, justSaved = true)
        }
        val open = _open.value ?: return
        val item = list.firstOrNull { it.hasId(open.id) }
        if (item == null) closeRecording() else if (item.id != open.id) show(item, open.justSaved)
    }

    fun selectMic(mic: Mic) {
        val before = this.mic.value.mic
        wantedMic.value = mic
        prefs.edit().putString("mic", mic.name).apply()
        if (mic != before && recording.value.phase in LIVE) engine.switchTo(mic)
    }

    fun startRecording() {
        // The recording would be cut off when Android closes the app.
        if (update.value.step == UpdateState.Step.Installing) return say("Installing the update. You can record right after.")
        player.close()
        closeRecording()
        viewModelScope.launch {
            recorder.soundCheck.cancel()
            RecordingService.start(recorder, mic.value.mic)
        }
    }

    fun stopRecording() = engine.stop()
    fun togglePause() = engine.togglePause()

    fun pressSoundCheck() {
        player.pause()
        recorder.soundCheck.press(mic.value.mic)
    }

    fun releaseSoundCheck() = recorder.soundCheck.release()

    fun toggleOpen(item: Recording) {
        if (_open.value?.id == item.id) closeRecording() else show(item)
    }

    private fun show(item: Recording, justSaved: Boolean = false) {
        val usual = sound("sound") ?: Sound.Original
        val sound = sound("sound-${item.id}") ?: usual
        // Work that was cut off when the app was closed starts again.
        val waiting = sound == Sound.Best && !item.saving && recorder.enhancer.best(item) == null
        if (waiting) makeBest(item)
        val heard = if (waiting) usual else sound
        _open.value = OpenRecording(item.id, sound, heard, justSaved)
        loadJob?.cancel()
        player.close()
        if (!item.saving) {
            loadJob = viewModelScope.launch { load(item, heard, 0, false) }
            recorder.transcriptions.load(item)
        }
    }

    fun closeRecording() {
        loadJob?.cancel()
        player.close()
        _open.value = null
    }

    private suspend fun load(item: Recording, sound: Sound, positionMs: Long, play: Boolean) {
        try {
            val uri = if (sound == Sound.Best) recorder.enhancer.best(item)?.let(Uri::fromFile) ?: item.uri else item.uri
            player.load(uri, quick = sound == Sound.Quick, positionMs, play)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("Recorder", "Playback failed", e)
            _messages.trySend("Couldn't open this recording")
        }
    }

    fun togglePlay() {
        viewModelScope.launch {
            loadJob?.join()
            if (playback.value.playing) player.pause() else player.play()
        }
    }

    fun pausePlayback() = player.pause()
    fun seek(positionMs: Long) = player.seek(positionMs)

    /** Picks the version to hear and share. The best one takes a while to make, and the previous one plays until then. */
    fun chooseSound(item: Recording, sound: Sound) {
        val current = _open.value?.takeIf { it.id == item.id } ?: return
        if (current.sound == sound) return
        remember(item, sound)
        _open.value = current.copy(sound = sound)
        if (sound == Sound.Best && recorder.enhancer.best(item) == null) makeBest(item) else hear(item, sound)
    }

    private fun makeBest(item: Recording) {
        recorder.enhancer.makeBest(item)
        try {
            BackgroundWorkService.start(recorder)
        } catch (e: IllegalStateException) { // Android doesn't allow it at the moment. The work goes on while the app is open.
            Log.w("Recorder", "No background work now", e)
        }
    }

    fun cancelBest(item: Recording) {
        recorder.enhancer.cancelBest(item.id)
    }

    private fun remember(item: Recording, sound: Sound) = prefs.edit().apply {
        putString("sound-${item.id}", sound.name)
        // The best version is never made without being asked for, so it's not a usual choice.
        if (sound != Sound.Best) putString("sound", sound.name)
    }.apply()

    private fun sound(key: String) = prefs.getString(key, null)?.let { name -> Sound.entries.firstOrNull { it.name == name } }

    /** Plays another version from the same position, so versions are easy to compare. */
    private fun hear(item: Recording, sound: Sound) {
        val current = _open.value?.takeIf { it.id == item.id } ?: return
        if (current.heard == sound) return
        _open.value = current.copy(heard = sound)
        val before = loadJob
        loadJob = viewModelScope.launch {
            before?.join()
            val now = playback.value
            load(item, sound, now.positionMs, now.playing)
        }
    }

    /** Once the best version is finished, it takes over. If it was cancelled or failed, the one that plays stays. */
    private fun bestEnded(id: Long) {
        val open = _open.value?.takeIf { it.id == id && it.sound == Sound.Best } ?: return
        val item = _items.value?.firstOrNull { it.id == id } ?: return
        if (recorder.enhancer.best(item) != null) return hear(item, Sound.Best)
        remember(item, open.heard)
        _open.value = open.copy(sound = open.heard)
    }

    fun rename(item: Recording, name: String) = attempt("Couldn't rename the recording") {
        withContext(Dispatchers.IO) {
            if (!item.saving) store.rename(item, name)
            else if (!recorder.saver.rename(-item.id, name)) {
                // It finished saving in the meantime.
                val id = checkNotNull(recorder.saver.saves.value.firstOrNull { it.key == -item.id }?.savedId)
                store.rename(store.get(id), name)
            }
        }
        _open.update { it?.copy(justSaved = false) }
        reload()
    }

    fun delete(item: Recording) = attempt("Couldn't delete the recording") {
        if (_open.value?.id == item.id) closeRecording()
        withContext(Dispatchers.IO) {
            store.delete(item)
            recorder.enhancer.forget(item)
            recorder.transcriptions.forget(item)
        }
        reload()
    }

    /** The chosen version as a file, or null if there is none yet. */
    private suspend fun file(item: Recording): java.io.File? = when (_open.value?.takeIf { it.id == item.id }?.sound) {
        Sound.Best -> recorder.enhancer.best(item) ?: null.also { say("The best version isn't finished yet. Pick Quick or Original to use one now.") }
        else -> coroutineScope {
            val notice = launch { delay(700); say("Preparing the file") } // Long recordings take a moment.
            recorder.enhancer.quick(item).also { notice.cancel() }
        }
    }

    /** Shares the chosen version. */
    fun share(item: Recording, toDrive: Boolean) = attempt("Couldn't share the recording") {
        val original = _open.value?.takeIf { it.id == item.id && it.sound != Sound.Original } == null
        val uri = if (original) item.uri else FileProvider.getUriForFile(recorder, "${recorder.packageName}.files", file(item) ?: return@attempt)
        _shares.send(ShareRequest(uri, "audio/mp4", toDrive))
    }

    fun chooseModel(model: SpeechModel) {
        _speechModel.value = model
        prefs.edit().putString("speechModel", model.name).apply()
    }

    fun transcribe(item: Recording, model: SpeechModel) = attempt("Couldn't start the transcription") {
        recorder.transcriptions.add(item, model)
        BackgroundWorkService.start(recorder)
    }

    fun cancelTranscription(item: Recording, model: SpeechModel) = recorder.transcriptions.cancel(item, model)

    fun shareText(item: Recording, model: SpeechModel, toClaude: Boolean) {
        val text = (transcripts.value[TranscriptKey(item.id, model)] as? Transcript.Done)?.text ?: return
        _texts.trySend(TextRequest(item.name, if (toClaude) forClaude(item.name, text) else text, toClaude))
    }

    fun saveCopy(item: Recording) = attempt("Couldn't save the copy") {
        val file = file(item) ?: return@attempt
        val uri = withContext(Dispatchers.IO) {
            store.save("${item.name} - improved") { fd ->
                file.inputStream().use { input -> java.io.FileOutputStream(fd).let { input.copyTo(it); it.flush() } }
            }
        }
        reload()
        _items.value?.firstOrNull { it.uri.lastPathSegment == uri.lastPathSegment }?.let { show(it, justSaved = true) }
    }

    fun say(text: String) {
        _messages.trySend(text)
    }

    private fun attempt(problem: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("Recorder", problem, e)
                _messages.send(problem)
            }
        }
    }

    override fun onCleared() = player.close()

    private companion object {
        /** Lets Claude repair words that the speech model misheard, which it can often tell from the context. */
        fun forClaude(name: String, text: String) = """
            |This is an automatic transcript of my voice note "$name". I mix German and English, often in one sentence, so some words are misheard or spelled the way they sound. Please correct those from context, keep my wording and both languages, and point out any place where you're not sure what I said.
            |
            |$text
        """.trimMargin()

        val LIVE = setOf(RecordingState.Phase.Recording, RecordingState.Phase.Paused)
    }
}
