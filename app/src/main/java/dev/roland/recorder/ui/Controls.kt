package dev.roland.recorder.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.roland.recorder.MicChoice
import dev.roland.recorder.R
import dev.roland.recorder.audio.Mic
import dev.roland.recorder.audio.SoundCheckState

@Composable
fun Glyph(@DrawableRes id: Int, tint: Color, modifier: Modifier = Modifier.size(22.dp), label: String? = null) =
    Icon(painterResource(id), label, modifier, tint)

/** One tap changes microphone. The choice is remembered. */
@Composable
fun MicSwitch(choice: MicChoice, onSelect: (Mic) -> Unit, onNoBluetooth: () -> Unit, background: Color, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().clip(CircleShape).background(background).padding(4.dp).selectableGroup()) {
        for (mic in Mic.entries) {
            val on = choice.mic == mic
            val missing = mic == Mic.Bluetooth && choice.bluetoothName == null
            val color = if (on) DockInk else if (missing) Color.White.copy(alpha = .65f) else Color.White
            Row(
                Modifier.weight(1f).height(48.dp).clip(CircleShape).background(if (on) Color.White else Color.Transparent)
                    .selectable(on, role = Role.RadioButton) { if (missing) onNoBluetooth() else onSelect(mic) }
                    .padding(horizontal = 12.dp),
                Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
            ) {
                Glyph(if (mic == Mic.Phone) R.drawable.ic_phone else R.drawable.ic_bluetooth, color, Modifier.size(18.dp))
                Text(
                    if (mic == Mic.Phone) "Phone" else choice.bluetoothName ?: "Bluetooth",
                    color = color, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Loudness bars. The newest is on the right. */
@Composable
fun LevelBars(levels: List<Float>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val width = 4.dp.toPx()
        val step = width + 3.dp.toPx()
        levels.asReversed().forEachIndexed { i, level ->
            val x = size.width - i * step - width
            if (x < 0) return@Canvas
            val h = maxOf(width, size.height * level)
            drawRoundRect(color, Offset(x, (size.height - h) / 2), Size(width, h), CornerRadius(width / 2))
        }
    }
}

/** Hold to record a test, let go to hear it. */
@Composable
fun SoundCheckButton(state: SoundCheckState, onPress: () -> Unit, onRelease: () -> Unit, modifier: Modifier = Modifier) {
    val phase = state.phase
    val haptics = LocalHapticFeedback.current
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    // The buzz means the microphone is live, which takes a moment with Bluetooth.
    LaunchedEffect(phase) { if (phase == SoundCheckState.Phase.Listening) haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
    val back = when (phase) {
        SoundCheckState.Phase.Listening -> Color.White
        SoundCheckState.Phase.Playing -> Color(0xFFFFD2C9)
        else -> LocalPalette.current.dockRaised
    }
    Row(
        modifier.height(76.dp).clip(CircleShape).background(back)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    press()
                    try { tryAwaitRelease() } finally { release() }
                })
            }
            .semantics {
                contentDescription = "Sound check"
                onClick(if (phase == SoundCheckState.Phase.Listening) "stop and play back" else "start") {
                    if (phase == SoundCheckState.Phase.Listening) release() else press()
                    true
                }
            }
            .padding(horizontal = 14.dp),
        Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        when (phase) {
            SoundCheckState.Phase.Idle -> {
                Glyph(R.drawable.ic_mic, Color.White)
                Column {
                    Text("Hold for sound check", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(state.message ?: "Plays back when you let go", color = Color(0xFFC3C5CF), fontSize = 13.sp, lineHeight = 16.sp, maxLines = 2)
                }
            }
            SoundCheckState.Phase.Connecting -> Text("Connecting Bluetooth", color = Color.White, fontWeight = FontWeight.SemiBold)
            SoundCheckState.Phase.Listening -> LevelBars(state.levels, DockInk, Modifier.weight(1f).height(48.dp))
            SoundCheckState.Phase.Playing -> {
                Glyph(R.drawable.ic_play, DockInk)
                LevelBars(state.levels, DockInk, Modifier.weight(1f).height(48.dp))
            }
        }
    }
}

@Composable
fun RecordButton(onClick: () -> Unit) {
    Box(
        Modifier.size(76.dp).clip(CircleShape).background(Red).clickable(role = Role.Button, onClickLabel = "record", onClick = onClick)
            .semantics { contentDescription = "Record" },
        Alignment.Center,
    ) { Box(Modifier.size(28.dp).background(Color.White, CircleShape)) }
}

@Composable
fun StopButton(tint: Color, onClick: () -> Unit) {
    Box(
        Modifier.size(76.dp).clip(CircleShape).background(Color.White).clickable(role = Role.Button, onClick = onClick),
        Alignment.Center,
    ) { Glyph(R.drawable.ic_stop, tint, Modifier.size(40.dp), "Stop and save") }
}

val CardShape = RoundedCornerShape(22.dp)
