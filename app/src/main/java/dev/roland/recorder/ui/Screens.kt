@file:OptIn(ExperimentalMaterial3Api::class)

package dev.roland.recorder.ui

import android.view.WindowManager
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import dev.roland.recorder.MicChoice
import dev.roland.recorder.OpenRecording
import dev.roland.recorder.R
import dev.roland.recorder.audio.Mic
import dev.roland.recorder.audio.PlayerState
import dev.roland.recorder.audio.RecordingState
import dev.roland.recorder.audio.RecordingState.Phase
import dev.roland.recorder.audio.Sound
import dev.roland.recorder.audio.SoundCheckState
import dev.roland.recorder.data.Names
import dev.roland.recorder.data.Recording
import dev.roland.recorder.data.RecordingStore
import dev.roland.recorder.transcribe.SpeechModel
import dev.roland.recorder.transcribe.Transcript
import dev.roland.recorder.transcribe.TranscriptKey
import dev.roland.recorder.update.UpdateState
import java.time.LocalDate
import java.util.Locale

data class UiState(
    val items: List<Recording>? = null,
    val open: OpenRecording? = null,
    val playback: PlayerState = PlayerState(),
    val mic: MicChoice = MicChoice(),
    val soundCheck: SoundCheckState = SoundCheckState(),
    val recording: RecordingState = RecordingState(),
    val transcripts: Map<TranscriptKey, Transcript> = emptyMap(),
    val speechModel: SpeechModel = SpeechModel.Cohere,
    val readyModels: Set<SpeechModel> = SpeechModel.entries.toSet(),
    /** Best versions that are being made, by recording id, and how far they are from 0 to 1. */
    val improving: Map<Long, Float> = emptyMap(),
    val update: UpdateState = UpdateState(),
)

interface UiActions {
    fun record() {}
    fun stop() {}
    fun togglePause() {}
    fun selectMic(mic: Mic) {}
    fun noBluetooth() {}
    fun pressSoundCheck() {}
    fun releaseSoundCheck() {}
    fun toggleOpen(item: Recording) {}
    fun togglePlay() {}
    fun seek(positionMs: Long) {}
    fun chooseSound(item: Recording, sound: Sound) {}
    fun cancelBest(item: Recording) {}
    fun rename(item: Recording, name: String) {}
    fun delete(item: Recording) {}
    fun share(item: Recording) {}
    fun sendToDrive(item: Recording) {}
    fun saveCopy(item: Recording) {}
    fun update() {}
    fun chooseModel(model: SpeechModel) {}
    fun transcribe(item: Recording, model: SpeechModel) {}
    fun cancelTranscription(item: Recording, model: SpeechModel) {}
    fun shareText(item: Recording, model: SpeechModel) {}
    fun sendToClaude(item: Recording, model: SpeechModel) {}
}

fun formatTime(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

private val tabular = TextStyle(fontFamily = Figtree, fontFeatureSettings = "tnum")

@Composable
fun RecorderScreen(state: UiState, actions: UiActions, snackbar: SnackbarHostState = remember { SnackbarHostState() }) {
    var renaming by rememberSaveable { mutableStateOf<Long?>(null) }
    var deleting by rememberSaveable { mutableStateOf<Long?>(null) }
    val p = LocalPalette.current
    Box(Modifier.fillMaxSize().background(p.app)) {
        Column(Modifier.fillMaxSize()) {
            Library(state, actions, { renaming = it.id }, { deleting = it.id }, Modifier.weight(1f))
            Dock(state, actions)
        }
        AnimatedVisibility(state.recording.phase != Phase.Idle, enter = fadeIn(), exit = fadeOut()) {
            LiveRecording(state, actions)
        }
        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 196.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SnackbarHost(snackbar)
            SavingBubble(state.items.orEmpty().any { it.saving } && state.recording.phase == Phase.Idle)
        }
    }
    state.items?.firstOrNull { it.hasId(renaming) }?.let { item ->
        RenameDialog(item.name, { renaming = null }) { renaming = null; actions.rename(item, it) }
    }
    state.items?.firstOrNull { it.hasId(deleting) }?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this recording?") },
            text = { Text(item.name) },
            confirmButton = { TextButton({ deleting = null; actions.delete(item) }) { Text("Delete", color = p.accentText) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Keep") } },
        )
    }
}

/** Only appears when saving takes long enough to notice. */
@Composable
private fun SavingBubble(visible: Boolean) {
    val p = LocalPalette.current
    AnimatedVisibility(visible, enter = fadeIn(tween(200, delayMillis = 300)), exit = fadeOut()) {
        Row(
            Modifier.padding(4.dp).clip(CircleShape).background(p.ink).padding(horizontal = 16.dp, vertical = 10.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), p.app, strokeWidth = 2.dp)
            Text("Saving", color = p.app, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun Library(state: UiState, actions: UiActions, onRename: (Recording) -> Unit, onDelete: (Recording) -> Unit, modifier: Modifier) {
    val p = LocalPalette.current
    val items = state.items ?: return Spacer(modifier)
    val listState = rememberLazyListState()
    var askedForUpdate by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.open?.id, state.open?.justSaved) { if (state.open?.justSaved == true) listState.animateScrollToItem(0) }
    val groups = remember(items) { items.groupBy { Names.date(it.name) ?: "Other" } }
    val today = LocalDate.now().toString()
    LazyColumn(
        modifier.fillMaxWidth(), listState,
        contentPadding = PaddingValues(
            start = 12.dp, end = 12.dp, bottom = 20.dp,
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 24.dp,
        ),
    ) {
        item("title") {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Recordings", color = p.ink, fontSize = 32.sp, fontWeight = FontWeight.Bold, lineHeight = 36.sp)
                // A new version shows up by itself, so then there is nothing to open.
                if (state.update.available == null) IconButton({ askedForUpdate = !askedForUpdate }) {
                    Glyph(R.drawable.ic_update, p.soft, label = "App update")
                }
            }
        }
        if (askedForUpdate || state.update.available != null || state.update.step != null) item("update") {
            UpdateCard(state.update, actions::update, Modifier.animateItem())
        }
        if (items.isEmpty()) item("empty") {
            Text(
                "Nothing here yet. Tap the red button to record. It's saved as soon as you stop.",
                Modifier.padding(12.dp), p.soft, 16.sp, lineHeight = 23.sp,
            )
        }
        groups.forEach { (date, recordings) ->
            item("day-$date") {
                Text(
                    if (date == today) "Today, $date" else date,
                    Modifier.padding(start = 12.dp, top = 18.dp, bottom = 4.dp), p.soft, 14.sp, fontWeight = FontWeight.SemiBold,
                )
            }
            items(recordings, { it.temporaryId ?: it.id }) { item ->
                RecordingRow(
                    item, state.open?.takeIf { it.id == item.id }, state, actions,
                    { onRename(item) }, { onDelete(item) }, Modifier.animateItem(),
                )
            }
        }
    }
}

@Composable
private fun RecordingRow(
    item: Recording, open: OpenRecording?, state: UiState, actions: UiActions,
    onRename: () -> Unit, onDelete: () -> Unit, modifier: Modifier,
) {
    val p = LocalPalette.current
    Column(
        modifier.fillMaxWidth().padding(vertical = if (open != null) 4.dp else 0.dp).clip(CardShape)
            .background(if (open != null) p.tint else Color.Transparent).animateContentSize(),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { actions.toggleOpen(item) }.heightIn(min = 56.dp).padding(12.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                if (item.saving) Text("Saving", color = p.soft, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                else if (open?.justSaved == true) Text("Saved", color = p.accentText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    Names.title(item.name), color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = if (open != null) 4 else 1, overflow = TextOverflow.Ellipsis, style = tabular,
                )
                if (open != null) Text(item.name + RecordingStore.EXT, color = p.soft, fontSize = 13.sp, lineHeight = 17.sp, style = tabular)
            }
            if (item.durationMs > 0) Text(formatTime(item.durationMs), color = p.soft, fontSize = 15.sp, style = tabular)
        }
        if (open != null) {
            // Everything but renaming needs the finished file.
            val ready = !item.saving
            val faded = if (ready) Modifier else Modifier.alpha(.35f)
            PlayerRow(state.playback, actions, ready, faded)
            SoundPanel(item, open, state.improving[item.id], actions, ready, faded)
            if (ready && open.sound != Sound.Original && open.sound == open.heard) {
                TextButton({ actions.saveCopy(item) }, Modifier.padding(horizontal = 4.dp)) { Text("Save this version as a copy", color = p.ink) }
            }
            if (ready) TranscriptPanel(item, state, actions)
            Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 12.dp)) {
                Action(R.drawable.ic_edit, "Rename", open.justSaved, onClick = onRename)
                Action(R.drawable.ic_share, "Share", enabled = ready) { actions.share(item) }
                Action(R.drawable.ic_cloud, "Drive", enabled = ready) { actions.sendToDrive(item) }
                Action(R.drawable.ic_delete, "Delete", enabled = ready, onClick = onDelete)
            }
        }
    }
}

@Composable
private fun PlayerRow(playback: PlayerState, actions: UiActions, enabled: Boolean, modifier: Modifier) {
    val p = LocalPalette.current
    Row(modifier.padding(horizontal = 12.dp).height(56.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Box(
            Modifier.size(52.dp).clip(CircleShape).background(p.ink).clickable(enabled, role = Role.Button) { actions.togglePlay() },
            Alignment.Center,
        ) {
            if (playback.playing) Glyph(R.drawable.ic_pause, p.app, label = "Pause") else Glyph(R.drawable.ic_play, p.app, label = "Play")
        }
        var dragging by remember { mutableStateOf(false) }
        var dragged by remember { mutableFloatStateOf(0f) }
        val length = playback.durationMs.coerceAtLeast(1).toFloat()
        val shown = if (dragging) dragged else playback.positionMs.toFloat().coerceIn(0f, length)
        val colors = SliderDefaults.colors(
            thumbColor = p.ink, activeTrackColor = p.ink, inactiveTrackColor = p.soft.copy(alpha = .3f),
            disabledActiveTrackColor = p.ink, disabledInactiveTrackColor = p.soft.copy(alpha = .3f),
        )
        Slider(
            shown, { dragging = true; dragged = it }, Modifier.weight(1f), enabled, valueRange = 0f..length,
            onValueChangeFinished = { actions.seek(dragged.toLong()); dragging = false },
            thumb = { Box(Modifier.size(16.dp).background(p.ink, CircleShape)) },
            track = {
                SliderDefaults.Track(
                    it, Modifier.height(4.dp), enabled, colors = colors, thumbTrackGapSize = 0.dp, drawStopIndicator = null, trackInsideCornerSize = 0.dp,
                )
            },
        )
        Text(formatTime(shown.toLong()), color = p.soft, fontSize = 13.sp, style = tabular)
    }
}

/** Lets you pick the version to hear and share, and shows how far the best one is. */
@Composable
private fun SoundPanel(item: Recording, open: OpenRecording, progress: Float?, actions: UiActions, enabled: Boolean, modifier: Modifier) {
    val p = LocalPalette.current
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text("Sound", color = p.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Choices(Sound.entries, open.sound, { it.label }, enabled) { actions.chooseSound(item, it) }
        }
        if (progress != null) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                Text("Making the best version. You can keep listening.", color = p.soft, fontSize = 13.sp, lineHeight = 17.sp)
                LinearProgressIndicator({ progress }, Modifier.fillMaxWidth(), p.ink, p.app, drawStopIndicator = {})
            }
            TextButton({ actions.cancelBest(item) }) { Text("Cancel", color = p.ink) }
        }
    }
}

/** A few short options side by side. The chosen one stands out. */
@Composable
internal fun <T> Choices(options: List<T>, chosen: T, label: (T) -> String, enabled: Boolean = true, onChoose: (T) -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.selectableGroup()) {
        for (option in options) Box(
            Modifier.height(48.dp).clip(RoundedCornerShape(12.dp))
                .selectable(option == chosen, enabled, Role.RadioButton) { onChoose(option) }.padding(horizontal = 12.dp),
            Alignment.Center,
        ) {
            Text(label(option), color = if (option == chosen) p.ink else p.soft, fontSize = 13.sp, fontWeight = if (option == chosen) FontWeight.SemiBold else FontWeight.Normal)
        }
    }
}

@Composable
internal fun androidx.compose.foundation.layout.RowScope.Action(
    @DrawableRes icon: Int, label: String, prominent: Boolean = false, enabled: Boolean = true, onClick: () -> Unit,
) {
    val p = LocalPalette.current
    Column(
        Modifier.weight(1f).alpha(if (enabled) 1f else .35f).clip(RoundedCornerShape(14.dp)).background(if (prominent) p.app else Color.Transparent)
            .clickable(enabled, role = Role.Button, onClick = onClick).padding(vertical = 9.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
    ) {
        Glyph(icon, p.ink)
        Text(label, color = p.ink, fontSize = 13.sp, fontWeight = if (prominent) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun Dock(state: UiState, actions: UiActions) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).background(p.dock)
            .navigationBarsPadding().padding(16.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        MicSwitch(state.mic, actions::selectMic, actions::noBluetooth, p.dockRaised)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SoundCheckButton(state.soundCheck, actions::pressSoundCheck, actions::releaseSoundCheck, Modifier.weight(1f))
            RecordButton(actions::record)
        }
    }
}

/** Fills the screen with red, so it's always obvious that sound is being recorded. Grey means it isn't. */
@Composable
private fun LiveRecording(state: UiState, actions: UiActions) {
    val live = state.recording
    val paused = live.phase == Phase.Paused
    val background by animateColorAsState(if (paused || live.phase == Phase.Starting) PausedGrey else Red, label = "background")
    val shade = Color.Black.copy(alpha = .2f)
    Column(
        Modifier.fillMaxSize().background(background).pointerInput(Unit) { detectTapGestures { } }
            .statusBarsPadding().navigationBarsPadding().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Text(formatTime(live.elapsedMs), color = Color.White, fontSize = 80.sp, fontWeight = FontWeight.SemiBold, style = tabular, maxLines = 1)
        Text(
            when {
                live.phase == Phase.Starting -> if (state.mic.mic == Mic.Bluetooth) "Connecting ${state.mic.bluetoothName}" else "Starting"
                live.switching -> "Switching microphone"
                paused -> "Paused"
                live.activeMic == Mic.Bluetooth -> "Recording with ${state.mic.bluetoothName ?: "Bluetooth"}"
                live.activeMic == Mic.Phone -> "Recording with phone mic"
                else -> "Recording"
            },
            Modifier.padding(top = 6.dp), Color.White, 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.weight(1f))
        LevelBars(live.levels, Color.White, Modifier.fillMaxWidth().height(150.dp))
        Spacer(Modifier.weight(1f))
        MicSwitch(state.mic, actions::selectMic, actions::noBluetooth, shade)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.weight(1f).height(76.dp).clip(CircleShape).background(shade).clickable(role = Role.Button) { actions.togglePause() },
                Arrangement.Center, Alignment.CenterVertically,
            ) {
                Glyph(if (paused) R.drawable.ic_mic else R.drawable.ic_pause, Color.White)
                Spacer(Modifier.width(10.dp))
                Text(if (paused) "Resume" else "Pause", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            StopButton(background, actions::stop)
        }
    }
}

/** The part after the ISO date starts out selected, so typing replaces the time and keeps the date. */
@Composable
fun RenameDialog(name: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(name, TextRange(Names.editableStart(name), name.length)))
    }
    val focus = remember { FocusRequester() }
    val valid = Names.sanitize(value.text).isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = {
            OpenKeyboard(focus)
            OutlinedTextField(
                value, { value = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                textStyle = TextStyle(fontFamily = Figtree, fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid) onSave(value.text) }),
            )
        },
        confirmButton = { TextButton({ onSave(value.text) }, enabled = valid) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/**
 * Focuses the field and opens the keyboard. Android ignores the request until the dialog's own window has
 * focus, so this waits for that. It must be called inside the dialog.
 */
@Composable
private fun OpenKeyboard(field: FocusRequester) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val keyboard = LocalSoftwareKeyboardController.current
    SideEffect { window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE) }
    LaunchedEffect(windowFocused) {
        if (windowFocused) {
            field.requestFocus()
            withFrameNanos { } // The field connects to the keyboard one frame after it gets focus.
            keyboard?.show()
        }
    }
}
