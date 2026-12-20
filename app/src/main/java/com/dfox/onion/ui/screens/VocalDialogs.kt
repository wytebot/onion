package com.dfox.onion.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dfox.onion.OnionViewModel
import com.dfox.onion.data.HARMONY_VOICES
import com.dfox.onion.data.Track
import com.dfox.onion.data.harmonyStackName
import com.dfox.onion.ui.components.LabeledSlider
import com.dfox.onion.ui.theme.OnionColors as C

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PolishDialog(vm: OnionViewModel, pid: String, track: Track, onClose: () -> Unit) {
    var clean by remember { mutableFloatStateOf(0.7f) }
    var power by remember { mutableFloatStateOf(0.6f) }
    var width by remember { mutableFloatStateOf(0.6f) }
    AlertDialog(
        onDismissRequest = onClose, containerColor = C.Surface2,
        title = { Text("Polish “${track.name}”", color = C.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Cleans room noise between phrases, shapes the tone, adds body and level, widens the voice and keeps peaks under control. Polishing always starts from your original take.", color = C.Text2)
                LabeledSlider("Clean-up", clean, { clean = it }, 0f..1f, "${(clean * 100).toInt()}%")
                LabeledSlider("Power", power, { power = it }, 0f..1f, "${(power * 100).toInt()}%")
                LabeledSlider("Width", width, { width = it }, 0f..1f, "${(width * 100).toInt()}%")
            }
        },
        confirmButton = { TextButton({ onClose(); vm.polishTrack(pid, track.id, clean, power, width) }) { Text("Polish", color = C.Accent) } },
        dismissButton = {
            Row {
                if (track.sourceFile != null) TextButton({ onClose(); vm.revertPolish(pid, track.id) }) { Text("Restore original", color = C.Text2) }
                TextButton(onClose) { Text("Cancel", color = C.Text2) }
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
/** [room]: layers this plan can still add (Free: none while its one layer is in use; Pro: up to 12 in all). Null while the plan is being checked. */
fun ChoirDialog(vm: OnionViewModel, pid: String, track: Track, room: Int?, onClose: () -> Unit) {
    val free = room ?: 0
    var count by remember { mutableIntStateOf(minOf(2, free.coerceAtLeast(1))) }
    var inKey by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onClose, containerColor = C.Surface2,
        title = { Text("Choir studio", color = C.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Builds harmony voices from “${track.name}”. Each voice becomes its own track, timed exactly with the original.", color = C.Text2)
                Text("${harmonyStackName(count)} · $count voice${if (count > 1) "s" else ""} added", color = C.Text)
                if (room == null) Text("Checking your plan… try again in a moment", color = C.Text2)
                else if (free == 0) Text("Free projects have one layer. Upgrade to Onion Pro to build a choir of up to ${HARMONY_VOICES.size} layers.", color = C.Accent)
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    (1..minOf(HARMONY_VOICES.size, free)).forEach { n -> FilterChip(count == n, { count = n }, { Text("$n") }) }
                }
                Text(HARMONY_VOICES.take(count).joinToString(" · ") { it.name }, color = C.Text2)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(inKey, { inKey = true }, { Text("Follow the key") })
                    FilterChip(!inKey, { inKey = false }, { Text("Fixed intervals") })
                }
                Text(if (inKey) "Voices stay inside the project's key and scale wherever the melody goes." else "Every note moves by the same interval, whatever the key.", color = C.Text2)
            }
        },
        confirmButton = { TextButton({ onClose(); vm.makeChoir(pid, track.id, count, inKey) }, enabled = (room ?: 0) > 0) { Text("Create", color = C.Accent) } },
        dismissButton = { TextButton(onClose) { Text("Cancel", color = C.Text2) } },
    )
}
