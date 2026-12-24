package com.dfox.onion.ui.studio

import com.dfox.onion.ui.components.MonitorVolumeSlider
import com.dfox.onion.data.VolumeScale
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dfox.onion.data.AutoTool
import com.dfox.onion.data.FxDef
import com.dfox.onion.data.fxAmountTapered
import com.dfox.onion.data.sliderToValue
import com.dfox.onion.data.valueToSlider
import com.dfox.onion.data.KEYS
import com.dfox.onion.data.Project
import com.dfox.onion.data.SCALES
import com.dfox.onion.data.Track
import com.dfox.onion.ui.theme.OnionColors as C
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val PanelBg = Color(0xFF1B1B1F)
private val PanelBorder = Color(0xFF2C2C32)

/** Same rounded dark card the web build uses for its clip menu and fade panel. */
private fun Modifier.panel(radius: Int = 14): Modifier =
    this.clip(RoundedCornerShape(radius.dp)).background(PanelBg).border(1.dp, PanelBorder, RoundedCornerShape(radius.dp))

class MenuItemSpec(val label: String, val icon: ImageVector, val danger: Boolean = false, val pro: Boolean = false, val run: () -> Unit)

/**
 * Clip actions, floating above (or below) the tapped clip. Items ignore taps for the first 150 ms so the tap that
 * opened the menu can't trigger one by accident; tap anywhere else, or scroll, to dismiss.
 */
/** The tap that opened the menu has already lifted (taps fire on pointer-up), so this only absorbs a double-tap. */
private const val TAP_GUARD_MS = 150L

@Composable
fun ClipMenuOverlay(items: List<MenuItemSpec>, anchor: Rect, rootOrigin: Offset, showPro: Boolean, onDismiss: () -> Unit) {
    val openedAt = remember { System.currentTimeMillis() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onDismiss() } }) {
        val gap = with(density) { 8.dp.toPx() }
        val margin = with(density) { 12.dp.toPx() }
        val topLimit = with(density) { 64.dp.toPx() }
        val maxW = constraints.maxWidth.toFloat()
        val maxH = constraints.maxHeight.toFloat()
        val left = (anchor.left - rootOrigin.x).coerceIn(margin, max(margin, maxW - size.width - margin))
        var top = anchor.top - rootOrigin.y - size.height - gap
        if (top < topLimit) top = min(maxH - size.height - margin, anchor.bottom - rootOrigin.y + gap)
        Column(
            Modifier
                .offset { IntOffset(left.roundToInt(), max(margin, top).roundToInt()) }
                .onSizeChanged { size = it }
                .width(216.dp)
                .heightIn(max = (maxH / density.density - 96f).dp)
                .panel()
                .pointerInput(Unit) { detectTapGestures { } }
                .verticalScroll(rememberScrollState())
        ) {
            items.forEachIndexed { i, item ->
                if (i > 0) HorizontalDivider(color = Color(0xFF26262B))
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 40.dp)
                        .clickable { if (System.currentTimeMillis() - openedAt >= TAP_GUARD_MS) item.run() }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        item.label, color = if (item.danger) C.Danger else C.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.pro && showPro) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "PRO", color = Color(0xFF2A1A00), fontSize = 9.sp, fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.clip(RoundedCornerShape(99.dp)).background(Color(0xFFF5C542)).padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Icon(item.icon, null, tint = if (item.danger) C.Danger else Color(0xFFB4B4BC), modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

/** Fade panel: In and Out sliders in milliseconds ("Off" at 0). Non-destructive, heard and drawn live; Done closes it. */
@Composable
fun FadePanelOverlay(
    track: Track, anchor: Rect?, rootOrigin: Offset,
    onBegin: () -> Unit, onChange: (Int, Int) -> Unit, onDone: () -> Unit,
) {
    var began by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val avail = windowMs(track)
    val maxFade = max(10, min(2000, avail))
    val fi = track.fadeInMs.coerceIn(0, maxFade)
    val fo = track.fadeOutMs.coerceIn(0, maxFade)
    fun change(a: Int, b: Int) { if (!began) { began = true; onBegin() }; onChange(a, b) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val margin = with(density) { 12.dp.toPx() }
        val topLimit = with(density) { 64.dp.toPx() }
        val maxH = constraints.maxHeight.toFloat()
        var top = if (anchor == null) with(density) { 80.dp.toPx() } else anchor.top - rootOrigin.y - size.height - with(density) { 4.dp.toPx() }
        if (anchor != null && top < topLimit) top = min(maxH - size.height - margin, anchor.bottom - rootOrigin.y + with(density) { 4.dp.toPx() })
        Column(
            Modifier
                .offset { IntOffset(margin.roundToInt(), max(margin, top).roundToInt()) }
                .onSizeChanged { size = it }
                .fillMaxWidth().padding(horizontal = 12.dp)
                .panel()
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Fade", color = C.Text, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Text(
                    "Done", color = C.Text, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onDone).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                FadeCol("In", fi, maxFade, Modifier.weight(1f)) { change(it, fo) }
                FadeCol("Out", fo, maxFade, Modifier.weight(1f)) { change(fi, it) }
            }
        }
    }
}

@Composable
private fun FadeCol(label: String, value: Int, max: Int, modifier: Modifier, onValue: (Int) -> Unit) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = C.Text2, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(if (value > 0) "${value}ms" else "Off", color = C.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value.toFloat(), onValueChange = { onValue(it.roundToInt()) }, valueRange = 0f..max.toFloat(),
            colors = studioSliderColors(), modifier = Modifier.height(32.dp),
        )
    }
}

@Composable
fun studioSliderColors(accent: Color = StudioPurple) = SliderDefaults.colors(
    thumbColor = Color.White, activeTrackColor = accent, inactiveTrackColor = C.Surface3,
)

/** Popup mixer: Live (input monitor) plus one fader per layer. */
@Composable
fun MixerCard(
    tracks: List<Track>, selectedId: String?, monitorOn: Boolean, recording: Boolean, level: Float,
    onMonitor: () -> Unit, onSelect: (String) -> Unit, onBeginEdit: () -> Unit, onVolume: (String, Float) -> Unit,
    onSolo: (String) -> Unit,
    monitorVolume: Float, onMonitorVolume: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(max = 380.dp).panel(16)
            .pointerInput(Unit) { detectTapGestures { } }
            .verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Headphones, null, tint = if (monitorOn) StudioPurple else C.Text2, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Live monitor", color = C.Text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(
                    if (monitorOn || recording) "Input level" else "Turn on to hear your mic through wired headphones",
                    color = C.Text3, fontSize = 11.sp,
                )
            }
            Switch(monitorOn, { onMonitor() }, colors = SwitchDefaults.colors(checkedTrackColor = C.AccentInk))
        }
        if (monitorOn || recording) {
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(99.dp)).background(C.Surface3)) {
                Box(Modifier.fillMaxWidth(level.coerceIn(0f, 1f)).height(4.dp).background(C.Ok))
            }
        }
        MonitorVolumeSlider(monitorVolume, onMonitorVolume)
        HorizontalDivider(color = Color(0xFF26262B))
        if (tracks.isEmpty()) {
            Text("Record a vocal and it gets its own fader here.", color = C.Text3, fontSize = 12.sp)
        }
        tracks.forEach { t ->
            var began by remember(t.id) { mutableStateOf(false) }
            val color = C.TrackColors[t.colorIndex % C.TrackColors.size]
            Column(Modifier.clickable { onSelect(t.id) }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        t.name, color = if (t.id == selectedId) StudioPurple else C.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (t.muted) Text("MUTED", color = C.Danger, fontSize = 9.sp, modifier = Modifier.padding(end = 8.dp))
                    Text(
                        "SOLO", color = if (t.solo) Color.Black else C.Text2, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(end = 8.dp).clip(RoundedCornerShape(99.dp))
                            .background(if (t.solo) StudioPurple else C.Surface3).clickable { onSolo(t.id) }.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    Text(VolumeScale.label(t.volume), color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = VolumeScale.linearToDb(t.volume),
                    onValueChange = { v -> if (!began) { onBeginEdit(); began = true }; onVolume(t.id, VolumeScale.dbToLinear(v)) },
                    onValueChangeFinished = { began = false },
                    valueRange = VolumeScale.MIN_DB..VolumeScale.MAX_DB, colors = studioSliderColors(color), modifier = Modifier.height(30.dp),
                )
            }
        }
    }
}

/**
 * Time Shift, live: the clip moves while the slider drags, so there is no Apply step. Done only closes the sheet.
 * The undo step is taken when the sheet opens.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeShiftSheet(track: Track, onChange: (Int) -> Unit, onDone: () -> Unit) {
    val base = remember(track.id) { track.offsetMs }                    // where the clip started when the sheet opened
    var delta by remember(track.id) { mutableStateOf(0) }
    fun set(d: Int) { val dd = d.coerceAtLeast(minOf(0, -2000 - base)); delta = dd; onChange(base + dd) }   // before time 0 the clip's start is skipped, up to 2 s
    ModalBottomSheet(onDismissRequest = onDone, containerColor = C.Surface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("TIME SHIFT", color = C.Text2, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text(track.name, color = C.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Move this clip earlier or later without changing its audio. Negative values pull it earlier to fix latency. The clip moves as you drag.", color = C.Text2, fontSize = 13.sp)
            Row {
                Text("Shift", color = C.Text2, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text("${if (delta > 0) "+" else ""}$delta ms", color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Slider(delta.toFloat(), { set(it.roundToInt()) }, valueRange = -300f..300f, colors = studioSliderColors())
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(-50, -10, 10, 50).forEach { v ->
                    OutlinedButton({ set((delta + v).coerceIn(-300, 300)) }, border = BorderStroke(1.dp, C.BorderStrong)) {
                        Text("${if (v > 0) "+" else ""}$v ms", color = C.Text)
                    }
                }
                TextButton({ set(0) }) { Text("Reset", color = C.Text2) }
            }
            Text(
                "Clip starts at %.2fs%s%s".format(base / 1000f, if (delta != 0) " → %.2fs".format((base + delta) / 1000f) else "", if (base + delta < 0) " (first ${-(base + delta)} ms not played)" else ""),
                color = C.Text3, fontSize = 12.sp,
            )
            androidx.compose.material3.Button(
                onClick = onDone, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = C.AccentInk, contentColor = Color.White),
            ) { Text("Done", fontWeight = FontWeight.SemiBold) }
        }
    }
}

/**
 * A single Strength slider (0..100) in a sheet. [live]: changes apply as you drag and the button only closes the sheet.
 * Otherwise the change applies when the confirm button is tapped (for work that renders a new take).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StrengthSheet(
    title: String, subtitle: String, initial: Int, live: Boolean, confirmLabel: String,
    onChange: (Int) -> Unit, onConfirm: (Int) -> Unit, onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = C.Surface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title.uppercase(), color = C.Text2, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = C.Text2, fontSize = 13.sp)
            Row {
                Text("Strength", color = C.Text2, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text("$value%", color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Slider(
                value.toFloat(),
                { v -> value = v.roundToInt(); if (live) onChange(value) },
                valueRange = 0f..100f, colors = studioSliderColors(),
            )
            androidx.compose.material3.Button(
                onClick = { if (!live) onConfirm(value); onDismiss() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = C.AccentInk, contentColor = Color.White),
            ) { Text(confirmLabel, fontWeight = FontWeight.SemiBold) }
        }
    }
}

/**
 * Strength card for one Auto tool, opened from its dock icon. The render tools apply the strength when the slider is let go (a new take is
 * rendered through [onApply]); Auto Fade follows the slider live through [onChange].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoStrengthSheet(
    tool: AutoTool, trackName: String, strength: Int, busy: Boolean, showPro: Boolean,
    onChange: (Int) -> Unit, onBegin: () -> Unit, onApply: (Int) -> Unit, onRemove: () -> Unit, onMore: () -> Unit, onDismiss: () -> Unit,
) {
    var value by remember(tool.key) { mutableStateOf(strength) }
    var dragging by remember(tool.key) { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = C.Surface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(trackName.uppercase(), color = C.Text2, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(if (tool.pro && showPro) "${tool.name} · PRO" else tool.name, color = C.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(tool.blurb, color = C.Text2, fontSize = 13.sp)
            Row {
                Text("Strength", color = C.Text2, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(if (value <= 0) "Off" else "$value%", color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Slider(
                value.toFloat(),
                { v ->
                    value = v.roundToInt()
                    if (!tool.renders) { if (!dragging) { dragging = true; onBegin() }; onChange(value) }
                },
                valueRange = 0f..100f, colors = studioSliderColors(), enabled = !busy,
                onValueChangeFinished = { dragging = false; if (tool.renders && value != strength) onApply(value) },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onRemove, Modifier.weight(1f).heightIn(min = 46.dp), border = BorderStroke(1.dp, C.BorderStrong)) { Text("Remove", color = C.Text) }
                OutlinedButton(onMore, Modifier.weight(1f).heightIn(min = 46.dp), border = BorderStroke(1.dp, C.BorderStrong)) { Text("All effects", color = C.Text) }
            }
            androidx.compose.material3.Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = C.AccentInk, contentColor = Color.White),
            ) { Text("Done", fontWeight = FontWeight.SemiBold) }
        }
    }
}

/** Strength popup for one effect icon under the dock: presets, a Strength slider and Remove. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EffectStrengthSheet(
    def: FxDef, track: Track, amount: Int, preset: String?,
    onAmount: (Int) -> Unit, onPreset: (String) -> Unit, onRemove: () -> Unit, onMore: () -> Unit, onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = C.Surface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(track.name.uppercase(), color = C.Text2, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(def.name, color = C.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (def.presets.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    def.presets.forEach { p -> FilterChip(preset == p, { onPreset(p) }, { Text(p, fontSize = 12.sp) }) }
                }
            }
            Row {
                Text("Strength", color = C.Text2, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(if (amount <= 0) "Off" else "$amount%", color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Slider(valueToSlider(amount, fxAmountTapered(def.key)), { onAmount(sliderToValue(it, fxAmountTapered(def.key))) }, valueRange = 0f..100f, colors = studioSliderColors())   // bent like a volume fader: a short move is already clearly audible
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onRemove, Modifier.weight(1f).heightIn(min = 46.dp), border = BorderStroke(1.dp, C.BorderStrong)) { Text("Remove", color = C.Text) }
                OutlinedButton(onMore, Modifier.weight(1f).heightIn(min = 46.dp), border = BorderStroke(1.dp, C.BorderStrong)) { Text("All effects", color = C.Text) }
            }
        }
    }
}

@Composable
fun SwitchRow(title: String, sub: String, on: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, color = C.Text, fontSize = 15.sp); if (sub.isNotEmpty()) Text(sub, color = C.Text2, fontSize = 12.sp) }
        Switch(on, { onToggle() }, colors = SwitchDefaults.colors(checkedTrackColor = C.AccentInk))
    }
}

/** Studio Settings: tempo and tap tempo, key, timeline grid and snap, metronome, mic timing. Grid and snap are remembered on this device. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioSettingsSheet(
    project: Project, metronomeOn: Boolean, latencyMs: Float?, calibrating: Boolean,
    gridOn: Boolean, snapOn: Boolean, keyBlend: Boolean, onKeyBlend: (Boolean) -> Unit,
    onBpm: (Int) -> Unit, onKey: (String, String) -> Unit, onGrid: (Boolean) -> Unit, onSnap: (Boolean) -> Unit,
    onMetronome: () -> Unit, onCalibrate: () -> Unit, onResetCalibration: () -> Unit,
    onSaved: () -> Unit, onResetAll: () -> Unit, onDismiss: () -> Unit,
) {
    var tempoText by remember(project.id) { mutableStateOf(project.bpm.toString()) }
    var taps by remember { mutableStateOf(listOf<Long>()) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Color(0xFF111114)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("SESSION & AUDIO", color = StudioPurple, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("Studio Settings", color = C.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Preferences are saved on this device and restored next time.", color = C.Text2, fontSize = 13.sp)

            Group("Project settings")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tempo", color = C.Text, fontSize = 15.sp)
                    Text("Tap tempo or enter BPM", color = C.Text3, fontSize = 12.sp)
                }
                OutlinedTextField(
                    tempoText, { v ->
                        tempoText = v.filter { it.isDigit() }.take(3)
                        tempoText.toIntOrNull()?.takeIf { it in 40..240 }?.let(onBpm)
                    },
                    modifier = Modifier.width(96.dp), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            OutlinedButton(
                {
                    val now = System.currentTimeMillis()
                    val recent = taps.filter { now - it < 4000 } + now
                    taps = recent
                    if (recent.size >= 2) {
                        val gaps = recent.zipWithNext { a, b -> b - a }.filter { it in 251..1999 }
                        if (gaps.isNotEmpty()) {
                            val bpm = (60000.0 / gaps.average()).roundToInt().coerceIn(40, 240)
                            tempoText = bpm.toString(); onBpm(bpm)
                        }
                    }
                },
                Modifier.fillMaxWidth().heightIn(min = 48.dp), border = BorderStroke(1.dp, C.BorderStrong), shape = RoundedCornerShape(12.dp),
            ) { Text("Tap tempo · ${taps.size} taps", color = C.Text, fontWeight = FontWeight.SemiBold) }
            Text("Quarter-note metronome and tempo-synced grid. Tap at least twice.", color = C.Text3, fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KEYS.forEach { k -> FilterChip(project.musicalKey == k, { onKey(k, project.scale) }, { Text(k) }) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SCALES.forEach { s -> FilterChip(project.scale == s, { onKey(project.musicalKey, s) }, { Text(s) }) }
            }
            SwitchRow("Key blend", "Gently tunes vocals to this key. Turn off for rap or speech", keyBlend) { onKeyBlend(!keyBlend) }

            Group("Timeline")
            SwitchRow("Display Grid", "", gridOn) { onGrid(!gridOn) }
            SwitchRow("Snap to Grid", "", snapOn) { onSnap(!snapOn) }

            Group("Audio")
            SwitchRow("Metronome", "Click plays during recording and playback", metronomeOn, onMetronome)
            Text(
                if (latencyMs != null) "Mic timing: ${latencyMs.roundToInt()} ms (measured)" else "Mic timing: automatic",
                color = C.Text2, fontSize = 13.sp,
            )
            OutlinedButton(
                onCalibrate, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !calibrating,
                border = BorderStroke(1.dp, C.BorderStrong), shape = RoundedCornerShape(12.dp),
            ) { Text(if (calibrating) "Listening…" else "Calibrate mic timing", color = C.Text) }
            if (latencyMs != null) TextButton(onResetCalibration) { Text("Back to automatic", color = C.Text2) }
            Text("Calibration plays six clicks through the speaker and measures the round trip. Disconnect wired and Bluetooth headphones first.", color = C.Text3, fontSize = 12.sp)

            Group("Project")
            OutlinedButton(
                { onDismiss(); onSaved() }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                border = BorderStroke(1.dp, C.BorderStrong), shape = RoundedCornerShape(12.dp),
            ) { Text("Saved settings", color = C.Text) }
            OutlinedButton(
                { onResetAll(); onDismiss() }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                border = BorderStroke(1.dp, C.BorderStrong), shape = RoundedCornerShape(12.dp),
            ) { Text("Reset all tracks", color = C.Danger) }
        }
    }
}

@Composable
private fun Group(title: String) {
    Spacer(Modifier.height(6.dp))
    Text(title.uppercase(), color = C.Text, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
}

/** The web build's toast: a dark pill with a green check, shown at the top. */
@Composable
fun StudioToast(message: String, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(14.dp)).background(Color(0xFF202024)).border(1.dp, Color(0xFF3A3A42), RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Default.Check, null, tint = C.Ok, modifier = Modifier.size(16.dp))
        Text(message, color = C.Text, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}
