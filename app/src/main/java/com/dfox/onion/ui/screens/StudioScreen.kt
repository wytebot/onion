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
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
    var fadeTrack by remember { mutableStateOf<Track?>(null) }
    var showPolish by remember { mutableStateOf(false) }
    var showChoir by remember { mutableStateOf(false) }
    var autoToolsOpen by remember { mutableStateOf(false) }
    fun voiceTrack(): Track? = p?.tracks?.firstOrNull { it.id == ui.selectedTrackId && it.kind != TrackKind.Beat } ?: p?.tracks?.firstOrNull { it.kind == TrackKind.Vocal && it.audioFile != null }
    var renameTrack by remember { mutableStateOf<Track?>(null) }
    var removeTrack by remember { mutableStateOf<Track?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var volumePanelOpen by remember { mutableStateOf(false) }
    var projectMenu by remember { mutableStateOf(false) }
    var importAsBeat by remember { mutableStateOf(true) }
    var timelineZoom by remember(id) { mutableFloatStateOf(1f) }
    var cropMode by remember(id) { mutableStateOf(false) }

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
            IconButton(onClick = { vm.undo(id) }, enabled = ui.canUndo) { Icon(Icons.Default.Undo, "Undo") }
            IconButton(onClick = { vm.redo(id) }, enabled = ui.canRedo) { Icon(Icons.Default.Redo, "Redo") }
            IconButton(onClick = { volumePanelOpen = true }) { Icon(Icons.Default.VolumeUp, "Track volumes and live monitor") }
            IconButton(onClick = { cropMode = !cropMode; if (cropMode && ui.selectedTrackId == null) vm.selectTrack(p.tracks.firstOrNull()?.id) }) { Icon(Icons.Default.Crop, if (cropMode) "Exit track crop" else "Crop track", tint = if (cropMode) C.Accent else C.Text) }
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
                Text(if (cropMode) "TRACK CROP · ${p.tracks.firstOrNull { it.id == ui.selectedTrackId }?.name ?: "Select track"}" else "TIMELINE", color = if (cropMode) C.Accent else C.Text2, fontSize = 10.sp)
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
                    cropMode = cropMode && ui.selectedTrackId == t.id,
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
            SheetAction("Fade In / Fade Out", Icons.Default.Tune) { vm.beginClipEditHistory(id); fadeTrack = t },
            SheetAction("Auto Fade", Icons.Default.AutoFixHigh) { val ms = ((t.durationSec * 1000).toInt() - t.trimStartMs - t.trimEndMs).coerceAtLeast(1); vm.beginClipEditHistory(id); vm.setClipFadesLive(id, t.id, minOf(180, ms / 4), minOf(260, ms / 4)) },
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
    fadeTrack?.let { original ->
        val current = p.tracks.firstOrNull { it.id == original.id } ?: original
        FadeEditorSheet(
            track = current,
            onFadeIn = { vm.setClipFadesLive(id, current.id, it, current.fadeOutMs) },
            onFadeOut = { vm.setClipFadesLive(id, current.id, current.fadeInMs, it) },
            onReset = { vm.setClipFadesLive(id, current.id, 0, 0) },
            onDismiss = { fadeTrack = null },
        )
    }
    renameTrack?.let { t -> TextPromptDialog("Rename track", t.name, onDismiss = { renameTrack = null }) { vm.renameTrack(id, t.id, it) } }
    removeTrack?.let { t -> ConfirmDialog("Delete “${t.name}”?", "The take is removed from this project.", "Delete", { removeTrack = null }) { vm.removeTrack(id, t.id) } }
    if (projectMenu) ActionSheet(p.name, listOf(
        SheetAction("Saved settings", Icons.Default.History) { onSaved() },
        SheetAction("Save all track settings", Icons.Default.Save) { vm.saveAllSettings(id); vm.notify("Saved") },
        SheetAction("Reset all tracks", Icons.Default.RestartAlt) { vm.resetAllTracks(id) },
    )) { projectMenu = false }
    if (settingsOpen) ProjectSettingsSheet(vm, p, ui.metronomeOn) { settingsOpen = false }
    if (volumePanelOpen) TrackVolumeSheet(p, ui.monitorOn, onMonitor = { vm.toggleMonitor() }, onVolume = { trackId, value -> vm.setVolumeLive(id, trackId, value) }, onBeginVolumeEdit = { vm.beginClipEditHistory(id) }, onDismiss = { volumePanelOpen = false })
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
private fun TrackRow(t: Track, selected: Boolean, armed: Boolean, onSelect: () -> Unit, onArm: () -> Unit, onMute: () -> Unit, onSolo: () -> Unit, onVolume: (Float) -> Unit, onPan: (Float) -> Unit, onOffset: (Int) -> Unit, onSeek: (Float) -> Unit, onTrimStart: (Int) -> Unit, onTrimEnd: (Int) -> Unit, onFadeIn: (Int) -> Unit, onFadeOut: (Int) -> Unit, onAutomationEnabled: (Boolean) -> Unit, onAutomationStart: (Float) -> Unit, onAutomationEnd: (Float) -> Unit, zoom: Float, cropMode: Boolean = false, onMore: () -> Unit) {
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
        // Tap selects/seeks. Long-press then drag is the only gesture that moves a clip,
        // allowing ordinary horizontal timeline scrolling without accidentally shifting audio.
        var clipDragging by remember(t.id) { mutableStateOf(false) }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Box(Modifier.width(this@BoxWithConstraints.maxWidth * zoom).height(42.dp).padding(vertical = 4.dp)) {
                    WaveformStrip(t.id, color.copy(alpha = if (t.muted) 0.3f else 1f),
                        Modifier.fillMaxSize()
                            .border(if (clipDragging) 2.dp else 0.dp, if (clipDragging) C.Accent else Color.Transparent, RoundedCornerShape(6.dp))
                            .then(
                                if (!cropMode) {
                                    Modifier
                                        .pointerInput(t.id, t.durationSec, t.offsetMs, zoom) {
                                            detectTapGestures(onTap = { pos ->
                                                onSelect()
                                                if (size.width > 0) onSeek((t.offsetMs / 1000f + (pos.x / size.width) * t.durationSec).coerceAtLeast(0f))
                                            })
                                        }
                                        .pointerInput(t.id, t.offsetMs) {
                                            var dragMs = 0f
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = { dragMs = 0f; clipDragging = true; onSelect() },
                                                onDragEnd = { clipDragging = false },
                                                onDragCancel = { clipDragging = false },
                                                onDrag = { change, drag ->
                                                    change.consume()
                                                    dragMs += drag.x * 10f
                                                    val wholeMs = dragMs.toInt()
                                                    if (kotlin.math.abs(wholeMs) >= 10) {
                                                        onOffset(wholeMs)
                                                        dragMs -= wholeMs.toFloat()
                                                    }
                                                }
                                            )
                                        }
                                } else Modifier
                            )
                    ) // Close WaveformStrip before drawing the crop overlay.
                    if (cropMode && t.durationSec > 0f) {
                        val maxMs = (t.durationSec * 1000f).toInt().coerceAtLeast(1)
                        var activeBoundary by remember(t.id) { mutableIntStateOf(0) }
                        Canvas(Modifier.fillMaxSize().pointerInput(t.id, t.trimStartMs, t.trimEndMs, maxMs) {
                            detectDragGestures(
                                onDragStart = { pos ->
                                    val startX = t.trimStartMs.toFloat() / maxMs * size.width
                                    val endX = (maxMs - t.trimEndMs).toFloat() / maxMs * size.width
                                    activeBoundary = if (kotlin.math.abs(pos.x - startX) <= kotlin.math.abs(pos.x - endX)) 1 else 2
                                },
                                onDragEnd = { activeBoundary = 0 },
                                onDragCancel = { activeBoundary = 0 },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val ms = ((change.position.x / size.width.coerceAtLeast(1)) * maxMs).toInt().coerceIn(0, maxMs)
                                    if (activeBoundary == 1) onTrimStart(ms.coerceAtMost(maxMs - t.trimEndMs))
                                    else if (activeBoundary == 2) onTrimEnd((maxMs - ms).coerceAtMost(maxMs - t.trimStartMs))
                                }
                            )
                        }) {
                            val sx = t.trimStartMs.toFloat() / maxMs * size.width
                            val ex = (maxMs - t.trimEndMs).toFloat() / maxMs * size.width
                            drawRect(C.Danger.copy(alpha = .22f), Offset.Zero, androidx.compose.ui.geometry.Size(sx, size.height))
                            drawRect(C.Danger.copy(alpha = .22f), Offset(ex, 0f), androidx.compose.ui.geometry.Size((size.width - ex).coerceAtLeast(0f), size.height))
                            drawLine(C.Accent, Offset(sx, 0f), Offset(sx, size.height), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                            drawLine(C.Accent, Offset(ex, 0f), Offset(ex, size.height), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                            drawCircle(C.Accent, 6.dp.toPx(), Offset(sx, size.height / 2))
                            drawCircle(C.Accent, 6.dp.toPx(), Offset(ex, size.height / 2))
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("CLIP ${if (t.offsetMs >= 0) "+" else ""}${t.offsetMs} ms", color = C.Text2, fontSize = 10.sp, modifier = Modifier.weight(1f))
            Text(if (clipDragging) "Moving clip…" else "Tap select · hold + drag to move · ⋮ for menu", color = C.Text2.copy(alpha = .75f), fontSize = 9.sp)
        }
        if (cropMode) {
            Text("Drag the vertical IN / OUT lines. Shaded audio is excluded; drag either line back to restore it. Undo / Redo is available in the toolbar.", color = C.Accent, fontSize = 10.sp, modifier = Modifier.padding(top = 5.dp, bottom = 2.dp))
        }
        if (t.durationSec > 0f) {
            val maxMs = (t.durationSec * 1000).toInt().coerceAtLeast(1)
            if (!cropMode) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("IN", color = C.Text2, fontSize = 9.sp, modifier = Modifier.width(36.dp))
                    Slider(t.trimStartMs.toFloat(), { onTrimStart(it.toInt().coerceAtMost(maxMs - t.trimEndMs)) }, valueRange = 0f..(maxMs - t.trimEndMs).coerceAtLeast(0).toFloat(), modifier = Modifier.weight(1f).height(25.dp))
                    Text("${t.trimStartMs}ms", color = C.Text2, fontSize = 9.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("OUT", color = C.Text2, fontSize = 9.sp, modifier = Modifier.width(36.dp))
                    Slider(t.trimEndMs.toFloat(), { onTrimEnd(it.toInt().coerceAtMost(maxMs - t.trimStartMs)) }, valueRange = 0f..(maxMs - t.trimStartMs).coerceAtLeast(0).toFloat(), modifier = Modifier.weight(1f).height(25.dp))
                    Text("${t.trimEndMs}ms", color = C.Text2, fontSize = 9.sp)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("AUTO", color = C.Text2, fontSize = 9.sp, modifier = Modifier.width(36.dp))
                Switch(t.automationEnabled, { /* automation is stored with the project and rendered by the native mixer */ onAutomationEnabled(it) }, modifier = Modifier.height(28.dp))
                Text("VOL", color = C.Text2, fontSize = 9.sp)
                Slider(t.automationStartVolume, onAutomationStart, valueRange = 0f..1.5f, modifier = Modifier.weight(1f).height(24.dp))
                Slider(t.automationEndVolume, onAutomationEnd, valueRange = 0f..1.5f, modifier = Modifier.weight(1f).height(24.dp))
            }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FadeEditorSheet(track: Track, onFadeIn: (Int) -> Unit, onFadeOut: (Int) -> Unit, onReset: () -> Unit, onDismiss: () -> Unit) {
    val available = ((track.durationSec * 1000).toInt() - track.trimStartMs - track.trimEndMs).coerceAtLeast(0)
    val maxFade = minOf(2000, available)
    val fadeIn = track.fadeInMs.coerceIn(0, maxFade)
    val fadeOut = track.fadeOutMs.coerceIn(0, (maxFade - fadeIn).coerceAtLeast(0))
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = C.Surface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("FADE", color = C.Text2, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text(track.name, color = C.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            FadeCurvePreview(fadeIn, fadeOut, available)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("FADE IN", color = C.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("Gradually rise from silence", color = C.Text2, fontSize = 10.sp)
                }
                Text(if (fadeIn == 0) "Off" else "${fadeIn} ms", color = C.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Slider(value = fadeIn.toFloat(), onValueChange = { onFadeIn(it.toInt().coerceAtMost((maxFade - fadeOut).coerceAtLeast(0))) }, valueRange = 0f..maxFade.toFloat(), steps = 0)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("FADE OUT", color = C.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("Gradually fall to silence", color = C.Text2, fontSize = 10.sp)
                }
                Text(if (fadeOut == 0) "Off" else "${fadeOut} ms", color = C.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Slider(value = fadeOut.toFloat(), onValueChange = { onFadeOut(it.toInt().coerceAtMost((maxFade - fadeIn).coerceAtLeast(0))) }, valueRange = 0f..maxFade.toFloat(), steps = 0)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onReset) { Text("Reset", color = C.Text2) }
                Button(onClick = onDismiss, colors = ButtonDefaults.buttonColors(containerColor = C.Accent)) { Text("Done", color = Color.White) }
            }
        }
    }
}

@Composable
private fun FadeCurvePreview(fadeInMs: Int, fadeOutMs: Int, durationMs: Int) {
    Canvas(Modifier.fillMaxWidth().height(88.dp).clip(RoundedCornerShape(12.dp)).background(C.Surface3).padding(8.dp)) {
        val w = size.width; val h = size.height; val mid = h * .82f; val peak = h * .12f
        val safeDuration = durationMs.coerceAtLeast(1)
        val left = (fadeInMs.toFloat() / safeDuration * w).coerceIn(0f, w)
        val right = (w - fadeOutMs.toFloat() / safeDuration * w).coerceIn(left, w)
        drawLine(C.Border, Offset(0f, mid), Offset(w, mid), 1.dp.toPx())
        val path = Path().apply {
            moveTo(0f, mid)
            if (left > 0f) quadraticTo(left * .45f, mid, left, peak) else lineTo(0f, peak)
            lineTo(right, peak)
            if (fadeOutMs > 0) quadraticTo(right + (w - right) * .55f, mid, w, mid) else lineTo(w, peak)
        }
        drawPath(path, C.Accent, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
        drawLine(C.Accent.copy(alpha = .55f), Offset(left, peak), Offset(left, h), 1.dp.toPx())
        drawLine(C.Accent.copy(alpha = .55f), Offset(right, peak), Offset(right, h), 1.dp.toPx())
        drawCircle(C.Accent, 5.dp.toPx(), Offset(left, peak))
        drawCircle(C.Accent, 5.dp.toPx(), Offset(right, peak))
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
private fun TrackVolumeSheet(
    project: Project,
    monitor: Boolean,
    onMonitor: () -> Unit,
    onVolume: (String, Float) -> Unit,
    onBeginVolumeEdit: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = C.Surface2) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("MIXER", color = C.Text2, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text("Track volume", color = C.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Headphones, contentDescription = null, tint = if (monitor) C.Accent else C.Text2)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Live input monitor", color = C.Text, fontWeight = FontWeight.SemiBold)
                    Text("Hear your microphone through connected headphones while recording.", color = C.Text2, fontSize = 11.sp)
                }
                Switch(checked = monitor, onCheckedChange = { onMonitor() })
            }
            HorizontalDivider(color = C.Border)
            if (project.tracks.isEmpty()) {
                Text("Record or import a layer to control its volume.", color = C.Text2, fontSize = 12.sp)
            } else {
                project.tracks.forEach { track ->
                    var historyStarted by remember(track.id) { mutableStateOf(false) }
                    val trackColor = C.TrackColors[track.colorIndex % C.TrackColors.size]
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(track.name, color = C.Text, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (track.muted) Text("MUTED", color = C.Danger, fontSize = 9.sp)
                            Spacer(Modifier.width(8.dp))
                            Text("${(track.volume * 100).toInt()}%", color = trackColor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Slider(
                            value = track.volume,
                            onValueChange = { value ->
                                if (!historyStarted) { onBeginVolumeEdit(); historyStarted = true }
                                onVolume(track.id, value)
                            },
                            onValueChangeFinished = { historyStarted = false },
                            valueRange = 0f..1.5f,
                            colors = SliderDefaults.colors(thumbColor = trackColor, activeTrackColor = trackColor, inactiveTrackColor = C.Surface3),
                            modifier = Modifier.fillMaxWidth().height(30.dp)
                        )
                    }
                }
            }
            Text("Volume changes affect the live mix and exported audio. Input monitoring requires headphones to prevent feedback.", color = C.Text2, fontSize = 10.sp)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectSettingsSheet(vm: OnionViewModel, p: Project, metronome: Boolean, onDismiss: () -> Unit) {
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
