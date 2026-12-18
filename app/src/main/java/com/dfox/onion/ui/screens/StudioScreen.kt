package com.dfox.onion.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dfox.onion.OnionViewModel
import com.dfox.onion.data.*
import com.dfox.onion.ui.components.*
import com.dfox.onion.ui.theme.OnionColors as C

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioScreen(vm: OnionViewModel, id: String, onBack: () -> Unit, onFx: () -> Unit, onReview: () -> Unit, onSaved: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val eng by vm.engineState.collectAsStateWithLifecycle()
    val p = ui.projects.firstOrNull { it.id == id }
    if (p == null) { LaunchedEffect(Unit) { onBack() }; return }
    val ctx = LocalContext.current
    var trackMenu by remember { mutableStateOf<Track?>(null) }
    var showPolish by remember { mutableStateOf(false) }
    var showChoir by remember { mutableStateOf(false) }
    var autoToolsOpen by remember { mutableStateOf(false) }
    fun voiceTrack(): Track? = p?.tracks?.firstOrNull { it.id == ui.selectedTrackId && it.kind != TrackKind.Beat } ?: p?.tracks?.firstOrNull { it.kind == TrackKind.Vocal && it.audioFile != null }
    var renameTrack by remember { mutableStateOf<Track?>(null) }
    var removeTrack by remember { mutableStateOf<Track?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var projectMenu by remember { mutableStateOf(false) }
    var importAsBeat by remember { mutableStateOf(true) }
    var timelineZoom by remember(id) { mutableFloatStateOf(1f) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.importAudio(id, uri, importAsBeat)
    }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.toggleRecord(id) else vm.notify("Microphone permission is needed to record")
    }
    fun record() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.toggleRecord(id)
        else micPerm.launch(Manifest.permission.RECORD_AUDIO)
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        OnionTopBar(p.name, onBack = { vm.stopAll(id); onBack() }, actions = {
            IconButton(onClick = { settingsOpen = true }) { Icon(Icons.Default.Tune, "Project settings") }
            IconButton(onClick = { projectMenu = true }) { Icon(Icons.Default.MoreVert, "More") }
        })
        Transport(eng.positionSec, p.lengthSec, eng.playing, eng.recording, eng.inputLevel,
            onPlay = vm::togglePlay, onStop = { vm.stopAll(id) }, onRecord = ::record, onSeek = vm::seekTo)
        if (eng.engineName.startsWith("Starting native audio")) {
            Text("Preparing the native audio engine…", color = C.Text2, fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp))
        } else if (eng.engineName.startsWith("Audio unavailable")) {
            Text("Native audio could not start. Recording and playback are disabled so no silent or fake takes are created.",
                color = C.Danger, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp))
        }

        if (p.tracks.isEmpty() && !eng.recording) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                EmptyState(Icons.Default.Mic, "Record or import",
                    "Tap the red button to record a vocal, or add a beat to sing over.") {
                    SubtleButton("Add a beat", { importAsBeat = true; picker.launch("audio/*") }, icon = Icons.Default.LibraryMusic)
                }
            }
        } else Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("TIMELINE", color = C.Text2, fontSize = 10.sp)
                Slider(timelineZoom, { timelineZoom = it }, valueRange = 0.5f..3f, modifier = Modifier.weight(1f).height(28.dp))
                Text("${"%.1f".format(timelineZoom)}×", color = C.Text2, fontSize = 10.sp)
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
            if (eng.recording) item("live") { LiveRow(eng.inputLevel) }
            items(p.tracks, key = { it.id }) { t ->
                TrackRow(
                    t, selected = ui.selectedTrackId == t.id, armed = ui.armedTrackId == t.id,
                    onSelect = { vm.selectTrack(t.id) }, onArm = { if (t.kind != TrackKind.Beat) vm.arm(t.id) },
                    onMute = { vm.toggleMute(id, t.id) }, onSolo = { vm.toggleSolo(id, t.id) },
                    onVolume = { vm.setVolume(id, t.id, it) },
                    onPan = { vm.setPan(id, t.id, it) },
                    onOffset = { vm.nudgeOffset(id, t.id, it) },
                    onSeek = { vm.seekTo(it) },
                    onTrimStart = { vm.setClipEdits(id, t.id, startMs = it) },
                    onTrimEnd = { vm.setClipEdits(id, t.id, endMs = it) },
                    onFadeIn = { vm.setClipEdits(id, t.id, fadeInMs = it) },
                    onFadeOut = { vm.setClipEdits(id, t.id, fadeOutMs = it) },
                    onAutomationEnabled = { vm.setAutomation(id, t.id, enabled = it) },
                    onAutomationStart = { vm.setAutomation(id, t.id, start = it) },
                    onAutomationEnd = { vm.setAutomation(id, t.id, end = it) },
                    zoom = timelineZoom,
                    onMore = { vm.selectTrack(t.id); trackMenu = t },
                )
            }
            }
        }
        Dock(
            onRecord = ::record, recording = eng.recording,
            onBeat = { importAsBeat = true; picker.launch("audio/*") },
            onFx = { if (p.tracks.isEmpty()) vm.notify("Record or import a track first") else { if (ui.selectedTrackId == null) vm.selectTrack(p.tracks.first().id); onFx() } },
            onAuto = { autoToolsOpen = true },
            onPolish = { if (voiceTrack() == null) vm.notify("Select a vocal take first") else showPolish = true },
            onChoir = { if (voiceTrack() == null) vm.notify("Select a vocal take first") else showChoir = true },
            onReview = { if (p.tracks.isEmpty()) vm.notify("Nothing to export yet") else onReview() },
        )
    }

    voiceTrack()?.let { vt ->
        if (showPolish) PolishDialog(vm, id, vt) { showPolish = false }
        if (showChoir) ChoirDialog(vm, id, vt) { showChoir = false }
    }
    ui.vocalBusy?.let { msg ->
        AlertDialog(onDismissRequest = {}, containerColor = C.Surface2, title = { Text(msg, color = C.Text) },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.Accent) }, confirmButton = {})
    }

    if (autoToolsOpen) {
        val target = voiceTrack()
        ActionSheet("Automatic tools", listOf(
            SheetAction("Auto Clean · PRO", Icons.Default.AutoFixHigh) { target?.let { vm.autoClean(id, it.id) } ?: vm.notify("Select a vocal take first") },
            SheetAction("Denoise Voice · PRO", Icons.Default.GraphicEq) { target?.let { vm.denoiseVoice(id, it.id) } ?: vm.notify("Select a vocal take first") },
            SheetAction("Auto Key Corrector · PRO", Icons.Default.Tune) { target?.let { vm.autoKeyCorrect(id, it.id) } ?: vm.notify("Select a vocal take first") },
            SheetAction("Phone Mic Fix · PRO", Icons.Default.Mic) { target?.let { vm.phoneMicFix(id, it.id) } ?: vm.notify("Select a vocal take first") },
            SheetAction("Repair Take · PRO", Icons.Default.Build) { target?.let { vm.repairTake(id, it.id) } ?: vm.notify("Select a vocal take first") },
            SheetAction("Auto Level", Icons.Default.Equalizer) { target?.let { vm.autoLevel(id, it.id) } ?: vm.notify("Select a vocal take first") },
        )) { autoToolsOpen = false }
    }

    trackMenu?.let { t ->
        ActionSheet(t.name, listOf(
            SheetAction("Effects", Icons.Default.GraphicEq) { vm.selectTrack(t.id); onFx() },
            SheetAction("Auto Clean · PRO", Icons.Default.AutoFixHigh) { vm.autoClean(id, t.id) },
            SheetAction("Denoise Voice · PRO", Icons.Default.GraphicEq) { vm.denoiseVoice(id, t.id) },
            SheetAction("Auto Key Corrector · PRO", Icons.Default.Tune) { vm.autoKeyCorrect(id, t.id) },
            SheetAction("Phone Mic Fix · PRO", Icons.Default.Mic) { vm.phoneMicFix(id, t.id) },
            SheetAction("Repair Take · PRO", Icons.Default.Build) { vm.repairTake(id, t.id) },
            SheetAction("Auto Level", Icons.Default.Equalizer) { vm.autoLevel(id, t.id) },
            SheetAction("Auto Fade", Icons.Default.Tune) { val ms = (t.durationSec * 1000).toInt().coerceAtLeast(1); vm.setClipEdits(id, t.id, fadeInMs = minOf(180, ms / 4), fadeOutMs = minOf(260, ms / 4)) },
            SheetAction("Rename", Icons.Default.Edit) { renameTrack = t },
            SheetAction("Duplicate", Icons.Default.ContentCopy) { vm.duplicateTrack(id, t.id) },
            SheetAction("Split clip into two parts", Icons.Default.CallSplit) { vm.splitTrack(id, t.id) },
            SheetAction("Merge with next split part", Icons.Default.MergeType) { vm.mergeSplitPart(id, t.id) },
            SheetAction("Move track up", Icons.Default.KeyboardArrowUp) { vm.moveTrack(id, t.id, -1) },
            SheetAction("Move track down", Icons.Default.KeyboardArrowDown) { vm.moveTrack(id, t.id, 1) },
            SheetAction("Reset trim and fades", Icons.Default.RestartAlt) { vm.setClipEdits(id, t.id, 0, 0, 0, 0) },
            SheetAction("Reset mix & effects", Icons.Default.RestartAlt) { vm.resetTrackEffects(id, t.id) },
            SheetAction("Delete track", Icons.Default.Delete, danger = true) { removeTrack = t },
        )) { trackMenu = null }
    }
    renameTrack?.let { t -> TextPromptDialog("Rename track", t.name, onDismiss = { renameTrack = null }) { vm.renameTrack(id, t.id, it) } }
    removeTrack?.let { t -> ConfirmDialog("Delete “${t.name}”?", "The take is removed from this project.", "Delete", { removeTrack = null }) { vm.removeTrack(id, t.id) } }
    if (projectMenu) ActionSheet(p.name, listOf(
        SheetAction("Saved settings", Icons.Default.History) { onSaved() },
        SheetAction("Save all track settings", Icons.Default.Save) { vm.saveAllSettings(id); vm.notify("Saved") },
        SheetAction("Reset all tracks", Icons.Default.RestartAlt) { vm.resetAllTracks(id) },
    )) { projectMenu = false }
    if (settingsOpen) ProjectSettingsSheet(vm, p, ui.monitorOn, ui.metronomeOn) { settingsOpen = false }
}

@Composable
private fun Transport(pos: Float, length: Float, playing: Boolean, recording: Boolean, level: Float, onPlay: () -> Unit, onStop: () -> Unit, onRecord: () -> Unit, onSeek: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp, 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(fmtTime(pos), fontFamily = FontFamily.Monospace, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = if (recording) C.Rec else C.Text)
                Text(if (recording) "Recording…" else "of ${fmtTime(length)}", color = C.Text2, fontSize = 12.sp)
            }
            RoundButton(Icons.Default.Stop, "Stop", C.Surface3, C.Text, onStop)
            Spacer(Modifier.width(10.dp))
            RoundButton(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Play", C.AccentInk, Color.White, onPlay)
        }
        if (length > 0f) Slider(pos.coerceIn(0f, length), onSeek, valueRange = 0f..length, modifier = Modifier.fillMaxWidth().height(26.dp), colors = SliderDefaults.colors(thumbColor = C.Accent, activeTrackColor = C.Accent, inactiveTrackColor = C.Surface3))
        if (recording) LinearProgressIndicator({ level }, Modifier.fillMaxWidth().padding(top = 8.dp).height(4.dp), color = C.Rec, trackColor = C.Surface3)
    }
}

@Composable
private fun RoundButton(icon: ImageVector, desc: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Box(Modifier.size(52.dp).clip(CircleShape).background(bg).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = fg, modifier = Modifier.size(26.dp))
    }
}

@Composable
private fun LiveRow(level: Float) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(14.dp)).background(C.Surface).border(1.dp, C.Rec, RoundedCornerShape(14.dp)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Mic, null, tint = C.Rec); Spacer(Modifier.width(10.dp))
        Text("Recording new take", Modifier.weight(1f), color = C.Text)
        Text("%d%%".format((level * 100).toInt()), color = C.Text2, fontSize = 12.sp)
    }
}

@Composable
private fun TrackRow(t: Track, selected: Boolean, armed: Boolean, onSelect: () -> Unit, onArm: () -> Unit, onMute: () -> Unit, onSolo: () -> Unit, onVolume: (Float) -> Unit, onPan: (Float) -> Unit, onOffset: (Int) -> Unit, onSeek: (Float) -> Unit, onTrimStart: (Int) -> Unit, onTrimEnd: (Int) -> Unit, onFadeIn: (Int) -> Unit, onFadeOut: (Int) -> Unit, onAutomationEnabled: (Boolean) -> Unit, onAutomationStart: (Float) -> Unit, onAutomationEnd: (Float) -> Unit, zoom: Float, onMore: () -> Unit) {
    val color = C.TrackColors[t.colorIndex % C.TrackColors.size]
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).clip(shape).background(C.Surface)
        .border(1.dp, if (selected) C.Accent else C.Border, shape).clickable(onClick = onSelect).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(when (t.kind) { TrackKind.Beat -> Icons.Default.MusicNote; TrackKind.Choir -> Icons.Default.Layers; else -> Icons.Default.Mic }, null, tint = color)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(t.name, color = C.Text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(buildString { append(if (t.durationSec > 0) fmtTime(t.durationSec) else "no audio yet"); val n = t.effects.count { it.value.enabled }; if (n > 0) append(" · $n fx") }, color = C.Text2, fontSize = 11.sp)
            }
            if (t.kind != TrackKind.Beat) ToggleChip("REC", armed, C.Rec, onArm)
            Spacer(Modifier.width(6.dp)); ToggleChip("M", t.muted, C.Danger, onMute)
            Spacer(Modifier.width(6.dp)); ToggleChip("S", t.solo, C.Ok, onSolo)
            IconButton(onMore, Modifier.size(36.dp)) { Icon(Icons.Default.MoreVert, "Actions for ${t.name}") }
        }
        // Timeline gestures: tap selects, horizontal drag nudges the clip, long-press opens its actions.
        // A fixed 100 px/second scale keeps the gesture predictable on small phone screens.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
            WaveformStrip(t.id, color.copy(alpha = if (t.muted) 0.3f else 1f),
                Modifier.width(this@BoxWithConstraints.maxWidth * zoom).height(42.dp).padding(vertical = 4.dp)
                    .pointerInput(t.id, t.durationSec, t.offsetMs, zoom) {
                        detectTapGestures(onTap = { pos -> onSelect(); if (size.width > 0) onSeek((t.offsetMs / 1000f + (pos.x / size.width) * t.durationSec).coerceAtLeast(0f)) }, onLongPress = { onMore() })
                    }
                    .pointerInput(t.id) {
                        var dragMs = 0f
                        detectDragGestures(onDragStart = { dragMs = 0f }) { change, drag ->
                            change.consume(); dragMs += drag.x * 10f
                            val wholeMs = dragMs.toInt()
                            if (kotlin.math.abs(wholeMs) >= 10) { onOffset(wholeMs); dragMs -= wholeMs.toFloat() }
                        }
                    }
                    )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("CLIP ${if (t.offsetMs >= 0) "+" else ""}${t.offsetMs} ms", color = C.Text2, fontSize = 10.sp, modifier = Modifier.weight(1f))
            Text("Tap select · hold menu · drag move", color = C.Text2.copy(alpha = .75f), fontSize = 9.sp)
        }
        if (t.durationSec > 0f) {
            val maxMs = (t.durationSec * 1000).toInt().coerceAtLeast(1)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("IN", color = C.Text2, fontSize = 9.sp, modifier = Modifier.width(28.dp))
                Slider(t.trimStartMs.toFloat(), { onTrimStart(it.toInt().coerceAtMost(maxMs - t.trimEndMs)) }, valueRange = 0f..(maxMs - t.trimEndMs).coerceAtLeast(0).toFloat(), modifier = Modifier.weight(1f).height(25.dp))
                Text("${t.trimStartMs}ms", color = C.Text2, fontSize = 9.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("OUT", color = C.Text2, fontSize = 9.sp, modifier = Modifier.width(28.dp))
                Slider(t.trimEndMs.toFloat(), { onTrimEnd(it.toInt().coerceAtMost(maxMs - t.trimStartMs)) }, valueRange = 0f..(maxMs - t.trimStartMs).coerceAtLeast(0).toFloat(), modifier = Modifier.weight(1f).height(25.dp))
                Text("${t.trimEndMs}ms", color = C.Text2, fontSize = 9.sp)
            }
            FadeCurveControl(t.fadeInMs, t.fadeOutMs, (maxMs - t.trimStartMs - t.trimEndMs).coerceAtLeast(1), onFadeIn, onFadeOut)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("AUTO", color = C.Text2, fontSize = 9.sp, modifier = Modifier.width(36.dp))
                Switch(t.automationEnabled, { /* automation is stored with the project and rendered by the native mixer */ onAutomationEnabled(it) }, modifier = Modifier.height(28.dp))
                Text("VOL", color = C.Text2, fontSize = 9.sp)
                Slider(t.automationStartVolume, onAutomationStart, valueRange = 0f..1.5f, modifier = Modifier.weight(1f).height(24.dp))
                Slider(t.automationEndVolume, onAutomationEnd, valueRange = 0f..1.5f, modifier = Modifier.weight(1f).height(24.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("VOL", color = C.Text2, fontSize = 9.sp, modifier = Modifier.width(28.dp))
            Slider(t.volume, onVolume, valueRange = 0f..1.5f,
                colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color, inactiveTrackColor = C.Surface3),
                modifier = Modifier.weight(1f).height(28.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("PAN", color = C.Text2, fontSize = 9.sp, modifier = Modifier.width(28.dp))
            Slider(t.pan, onPan, valueRange = -1f..1f,
                colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color, inactiveTrackColor = C.Surface3),
                modifier = Modifier.weight(1f).height(26.dp))
            Text(when { t.pan < -0.05f -> "L"; t.pan > 0.05f -> "R"; else -> "C" }, color = C.Text2, fontSize = 10.sp, modifier = Modifier.width(18.dp))
        }
    }
}

@Composable
private fun FadeCurveControl(fadeInMs: Int, fadeOutMs: Int, durationMs: Int, onFadeIn: (Int) -> Unit, onFadeOut: (Int) -> Unit) {
    val currentIn by rememberUpdatedState(fadeInMs)
    val currentOut by rememberUpdatedState(fadeOutMs)
    val sendIn by rememberUpdatedState(onFadeIn)
    val sendOut by rememberUpdatedState(onFadeOut)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("FADE", color = C.Text2, fontSize = 9.sp, modifier = Modifier.width(36.dp))
        Canvas(Modifier.weight(1f).height(34.dp).pointerInput(durationMs) {
            var active = 0
            detectDragGestures(onDragStart = { start ->
                val left = currentIn.toFloat() / durationMs * size.width
                val right = size.width - currentOut.toFloat() / durationMs * size.width
                active = if (kotlin.math.abs(start.x - left) <= kotlin.math.abs(start.x - right)) 0 else 1
            }) { change, _ ->
                change.consume()
                val ratio = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                if (active == 0) sendIn((ratio * durationMs).toInt().coerceAtMost(durationMs - currentOut))
                else sendOut(((1f - ratio) * durationMs).toInt().coerceAtMost(durationMs - currentIn))
            }
        }) {
            val left = (fadeInMs.toFloat() / durationMs * size.width).coerceIn(0f, size.width)
            val right = (size.width - fadeOutMs.toFloat() / durationMs * size.width).coerceIn(left, size.width)
            val mid = size.height * .72f
            val top = size.height * .18f
            drawLine(C.Border, Offset(0f, mid), Offset(size.width, mid), 2.dp.toPx())
            val fadeInPath = Path().apply { moveTo(0f, mid); quadraticTo(left * .45f, mid, left, top) }
            val fadeOutPath = Path().apply { moveTo(right, top); quadraticTo(right + (size.width - right) * .55f, mid, size.width, mid) }
            drawPath(fadeInPath, C.Accent, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
            drawPath(fadeOutPath, C.Accent, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
            drawLine(C.Accent, Offset(left, top), Offset(left, size.height), 1.dp.toPx())
            drawLine(C.Accent, Offset(right, top), Offset(right, size.height), 1.dp.toPx())
            drawCircle(C.Accent, 5.dp.toPx(), Offset(left, top))
            drawCircle(C.Accent, 5.dp.toPx(), Offset(right, top))
        }
        Text("IN / OUT", color = C.Text2, fontSize = 9.sp)
    }
}

@Composable
private fun ToggleChip(label: String, on: Boolean, activeColor: Color, onClick: () -> Unit) {
    Box(Modifier.height(30.dp).widthIn(min = 30.dp).clip(RoundedCornerShape(8.dp))
        .background(if (on) activeColor else C.Surface3).clickable(onClick = onClick).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (on) Color.White else C.Text2)
    }
}

@Composable
private fun Dock(onRecord: () -> Unit, recording: Boolean, onBeat: () -> Unit, onFx: () -> Unit, onAuto: () -> Unit, onPolish: () -> Unit, onChoir: () -> Unit, onReview: () -> Unit) {
    Surface(color = C.Surface, tonalElevation = 0.dp) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DockButton(Icons.Default.LibraryMusic, "Beat", onBeat)
            DockButton(Icons.Default.GraphicEq, "FX", onFx)
            Box(Modifier.size(64.dp).clip(CircleShape).background(C.Rec).clickable(onClick = onRecord), contentAlignment = Alignment.Center) {
                Icon(if (recording) Icons.Default.Stop else Icons.Default.Mic, if (recording) "Stop recording" else "Record", tint = Color.White, modifier = Modifier.size(30.dp))
            }
            DockButton(Icons.Default.AutoFixHigh, "Auto · Pro", onAuto)
            DockButton(Icons.Default.AutoFixHigh, "Polish", onPolish)
            DockButton(Icons.Default.Layers, "Choir", onChoir)
            DockButton(Icons.Default.IosShare, "Export", onReview)
        }
    }
}

@Composable
private fun DockButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, label, tint = C.Text2); Text(label, fontSize = 10.sp, color = C.Text2)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectSettingsSheet(vm: OnionViewModel, p: Project, monitor: Boolean, metronome: Boolean, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismiss, containerColor = C.Surface2) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Project settings", fontWeight = FontWeight.SemiBold, color = C.Text, fontSize = 18.sp)
            LabeledSlider("Tempo", p.bpm.toFloat(), { vm.setBpm(p.id, it.toInt()) }, 40f..240f, "${p.bpm} BPM")
            Text("Key", color = C.Text2, fontSize = 13.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KEYS.forEach { k -> FilterChip(p.musicalKey == k, { vm.setKey(p.id, k, p.scale) }, { Text(k) }) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SCALES.forEach { s -> FilterChip(p.scale == s, { vm.setKey(p.id, p.musicalKey, s) }, { Text(s) }) }
            }
            SwitchRow("Input monitoring", "Needs headphones — turns off if they're unplugged", monitor) { vm.toggleMonitor() }
            SwitchRow("Metronome", "Click track while recording", metronome) { vm.toggleMetronome() }
        }
    }
}

@Composable
fun SwitchRow(title: String, sub: String, on: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, color = C.Text); Text(sub, color = C.Text2, fontSize = 12.sp) }
        Switch(on, { onToggle() }, colors = SwitchDefaults.colors(checkedTrackColor = C.AccentInk))
    }
}
