package dev.roland.recorder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.roland.recorder.data.Recording
import dev.roland.recorder.transcribe.SpeechModel
import dev.roland.recorder.transcribe.Transcript
import dev.roland.recorder.transcribe.TranscriptKey

private const val PREVIEW_LINES = 6

/** Offers the transcription, shows how far it is, and then shows the text. Every model has its own transcript. */
@Composable
internal fun TranscriptPanel(item: Recording, state: UiState, actions: UiActions) {
    val p = LocalPalette.current
    var picked by rememberSaveable(item.id) { mutableStateOf<SpeechModel?>(null) }
    var asking by rememberSaveable(item.id) { mutableStateOf(false) }
    // Until the user picks one here, a model that already has something to show goes before the usual one.
    val model = picked ?: (listOf(state.speechModel) + SpeechModel.entries).firstOrNull { TranscriptKey(item.id, it) in state.transcripts } ?: state.speechModel
    val transcript = state.transcripts[TranscriptKey(item.id, model)]
    val start = { if (model in state.readyModels) actions.transcribe(item, model) else asking = true }
    val switch = @Composable { Choices(SpeechModel.entries, model, { it.title }) { picked = it; actions.chooseModel(it) } }
    when (transcript) {
        null -> Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            TextButton(start) { Text("Transcribe", color = p.ink) }
            switch()
        }
        is Transcript.Failed -> Column(Modifier.padding(horizontal = 4.dp)) {
            Text(transcript.reason, Modifier.padding(horizontal = 12.dp), p.soft, 14.sp, lineHeight = 19.sp)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                TextButton(start) { Text("Try again", color = p.ink) }
                switch()
            }
        }
        is Transcript.Working -> Row(Modifier.padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                val percent = transcript.progress?.let { ", ${(it * 100).toInt()}%" }.orEmpty()
                Text(transcript.step.label + percent, color = p.soft, fontSize = 13.sp)
                LinearProgressIndicator({ transcript.progress ?: 0f }, Modifier.fillMaxWidth(), p.ink, p.app, drawStopIndicator = {})
            }
            TextButton({ actions.cancelTranscription(item, model) }) { Text("Cancel", color = p.ink) }
        }
        is Transcript.Done -> TranscriptText(item, model, transcript.text, switch, actions)
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Download the ${model.title} model?") },
        text = { Text("Transcription runs on this phone and needs a one-time download of ${model.downloadMegabytes} MB. Wi-Fi is best. Your recordings are not uploaded.") },
        confirmButton = { TextButton({ asking = false; actions.transcribe(item, model) }) { Text("Download") } },
        dismissButton = { TextButton({ asking = false }) { Text("Not now") } },
    )
}

@Composable
private fun TranscriptText(item: Recording, model: SpeechModel, text: String, switch: @Composable () -> Unit, actions: UiActions) {
    val p = LocalPalette.current
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    var cut by rememberSaveable(item.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(16.dp)).background(p.app)) {
        Box(Modifier.padding(horizontal = 2.dp)) { switch() }
        SelectionContainer(Modifier.padding(horizontal = 14.dp)) {
            Text(
                text, color = p.ink, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Normal,
                maxLines = if (expanded) Int.MAX_VALUE else PREVIEW_LINES, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) cut = it.hasVisualOverflow },
            )
        }
        Row(Modifier.padding(horizontal = 2.dp)) {
            TextButton({ actions.sendToClaude(item, model) }) { Text("Send to Claude", color = p.ink) }
            TextButton({ actions.shareText(item, model) }) { Text("Share text", color = p.ink) }
            if (cut) TextButton({ expanded = !expanded }) { Text(if (expanded) "Less" else "More", color = p.ink) }
        }
    }
}
