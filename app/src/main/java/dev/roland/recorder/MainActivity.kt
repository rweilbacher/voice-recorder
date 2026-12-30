package dev.roland.recorder

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.roland.recorder.audio.Mic
import dev.roland.recorder.audio.Sound
import dev.roland.recorder.audio.RecordingState.Phase
import dev.roland.recorder.data.Recording
import dev.roland.recorder.transcribe.SpeechModel
import dev.roland.recorder.ui.RecorderScreen
import dev.roland.recorder.ui.RecorderTheme
import dev.roland.recorder.ui.UiActions
import dev.roland.recorder.ui.UiState
import dev.roland.recorder.update.UpdateRequest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: RecorderViewModel by viewModels()
    private var recordAfterPermission = false

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (!hasMic()) vm.say(NO_MIC)
        else if (recordAfterPermission) vm.startRecording()
    }

    private val allowInstalling = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (packageManager.canRequestPackageInstalls()) vm.update()
    }

    private fun handle(request: UpdateRequest) {
        try {
            when (request) {
                UpdateRequest.AllowInstalling ->
                    allowInstalling.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", packageName, null)))
                is UpdateRequest.Confirm -> startActivity(request.intent)
            }
        } catch (_: ActivityNotFoundException) {
            vm.say("This phone doesn't let apps install updates")
        }
    }

    private fun hasMic() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Returns true when the microphone may be used. Otherwise asks, and records right after if [thenRecord]. */
    private fun ensureMic(thenRecord: Boolean): Boolean {
        if (hasMic()) return true
        recordAfterPermission = thenRecord
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        askPermission.launch(wanted.toTypedArray())
        return false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            // Android ignores these while the app isn't on the screen.
            repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.updateRequests.collect(::handle) }
        }
        setContent {
            RecorderTheme {
                val items by vm.items.collectAsStateWithLifecycle()
                val open by vm.open.collectAsStateWithLifecycle()
                val playback by vm.playback.collectAsStateWithLifecycle()
                val mic by vm.mic.collectAsStateWithLifecycle()
                val soundCheck by vm.soundCheck.collectAsStateWithLifecycle()
                val recording by vm.recording.collectAsStateWithLifecycle()
                val improving by vm.improving.collectAsStateWithLifecycle()
                val transcripts by vm.transcripts.collectAsStateWithLifecycle()
                val speechModel by vm.speechModel.collectAsStateWithLifecycle()
                val readyModels by vm.readyModels.collectAsStateWithLifecycle()
                val update by vm.update.collectAsStateWithLifecycle()
                val snackbar = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()

                LaunchedEffect(Unit) {
                    vm.messages.collect { text ->
                        val result = snackbar.showSnackbar(text, if (text == NO_MIC) "Settings" else null)
                        if (result == SnackbarResult.ActionPerformed) {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                        }
                    }
                }
                LaunchedEffect(Unit) { vm.shares.collect(::share) }
                LaunchedEffect(Unit) { vm.texts.collect(::share) }
                LaunchedEffect(recording.phase == Phase.Idle) {
                    if (recording.phase == Phase.Idle) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                BackHandler(open != null && recording.phase == Phase.Idle) { vm.closeRecording() }

                val actions = remember {
                    object : UiActions {
                        override fun record() { if (ensureMic(thenRecord = true)) vm.startRecording() }
                        override fun stop() = vm.stopRecording()
                        override fun togglePause() = vm.togglePause()
                        override fun selectMic(mic: Mic) = vm.selectMic(mic)
                        override fun noBluetooth() {
                            scope.launch {
                                val result = snackbar.showSnackbar("No Bluetooth microphone connected", "Connect")
                                if (result == SnackbarResult.ActionPerformed) startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                            }
                        }
                        override fun pressSoundCheck() { if (ensureMic(thenRecord = false)) vm.pressSoundCheck() }
                        override fun releaseSoundCheck() = vm.releaseSoundCheck()
                        override fun toggleOpen(item: Recording) = vm.toggleOpen(item)
                        override fun togglePlay() = vm.togglePlay()
                        override fun seek(positionMs: Long) = vm.seek(positionMs)
                        override fun chooseSound(item: Recording, sound: Sound) = vm.chooseSound(item, sound)
                        override fun cancelBest(item: Recording) = vm.cancelBest(item)
                        override fun rename(item: Recording, name: String) = vm.rename(item, name)
                        override fun delete(item: Recording) = vm.delete(item)
                        override fun share(item: Recording) = vm.share(item, toDrive = false)
                        override fun sendToDrive(item: Recording) = vm.share(item, toDrive = true)
                        override fun saveCopy(item: Recording) = vm.saveCopy(item)
                        override fun update() = vm.update()
                        override fun chooseModel(model: SpeechModel) = vm.chooseModel(model)
                        override fun transcribe(item: Recording, model: SpeechModel) = vm.transcribe(item, model)
                        override fun cancelTranscription(item: Recording, model: SpeechModel) = vm.cancelTranscription(item, model)
                        override fun shareText(item: Recording, model: SpeechModel) = vm.shareText(item, model, toClaude = false)
                        override fun sendToClaude(item: Recording, model: SpeechModel) = vm.shareText(item, model, toClaude = true)
                    }
                }
                RecorderScreen(UiState(items, open, playback, mic, soundCheck, recording, transcripts, speechModel, readyModels, improving, update), actions, snackbar)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.refresh()
    }

    private fun share(request: ShareRequest) {
        val send = Intent(Intent.ACTION_SEND).setType(request.mimeType)
            .putExtra(Intent.EXTRA_STREAM, request.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, request.uri)
        try {
            startActivity(if (request.toDrive) send.setPackage(DRIVE) else Intent.createChooser(send, null))
        } catch (_: ActivityNotFoundException) {
            vm.say(if (request.toDrive) "Google Drive isn't installed on this phone" else "No app can receive this file")
        }
    }

    private fun share(request: TextRequest) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, request.title).putExtra(Intent.EXTRA_TEXT, request.text)
        try {
            startActivity(if (request.toClaude) Intent(send).setPackage(CLAUDE) else Intent.createChooser(send, null))
        } catch (_: ActivityNotFoundException) {
            // Claude isn't installed or doesn't take text this way, so let the person choose.
            startActivity(Intent.createChooser(send, null))
        }
    }

    private companion object {
        const val CLAUDE = "com.anthropic.claude"
        const val DRIVE = "com.google.android.apps.docs"
        const val NO_MIC = "Recorder needs the microphone permission"
    }
}
