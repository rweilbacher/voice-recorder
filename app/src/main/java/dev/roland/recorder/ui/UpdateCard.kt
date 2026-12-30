package dev.roland.recorder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.roland.recorder.update.UpdateState

/** Shows the version and gets the latest one. */
@Composable
internal fun UpdateCard(state: UpdateState, onUpdate: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val step = state.step
    Column(
        modifier.fillMaxWidth().padding(top = 12.dp).clip(CardShape).background(p.tint).padding(16.dp),
        Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text(
                    if (state.available != null) "Recorder ${state.available} is available" else "Recorder ${state.installed}",
                    color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                )
                val percent = state.progress?.let { ", ${(it * 100).toInt()}%" }.orEmpty()
                val detail = when {
                    step != null -> step.label + percent
                    state.message != null -> state.message
                    state.available != null -> "You have ${state.installed}"
                    else -> "Checks for a new version every night"
                }
                Text(detail, color = p.soft, fontSize = 14.sp, lineHeight = 19.sp)
            }
            if (step == null) Button(onUpdate) { Text("Update now", fontWeight = FontWeight.SemiBold) }
        }
        if (state.progress != null) LinearProgressIndicator({ state.progress }, Modifier.fillMaxWidth(), p.ink, p.app, drawStopIndicator = {})
    }
}
