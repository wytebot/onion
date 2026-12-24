package com.dfox.onion.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dfox.onion.OnionViewModel
import com.dfox.onion.VoiceUi
import com.dfox.onion.voiceUi
import com.dfox.onion.data.*
import com.dfox.onion.ui.components.*
import com.dfox.onion.ui.studio.*
import com.dfox.onion.ui.theme.OnionColors as C
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.abs

private class ClipAnchor(val trackId: String, val rect: androidx.compose.ui.geometry.Rect?)
private class PasteSpot(val trackId: String, val sec: Float, val rect: androidx.compose.ui.geometry.Rect)

private val ModeActiveBg = Color(0xFF37203A)
private val ModeActiveFg = Color(0xFFCD71DB)

/**
 * The studio, laid out and driven like the web build: Lyrics/Studio switch up top, a mono time readout, the timeline
 * (clips with real waveforms, a draggable playhead, long-press to move, handles to crop), the editing toolbar and the
 * rounded recording dock with the effect icons underneath.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioScreen(vm: OnionViewModel, id: String, onBack: () -> Unit, onFx: () -> Unit, onReview: () -> Unit, onSaved: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val eng by vm.engineState.collectAsStateWithLifecycle()
    val readout = remember { ReadoutClock() }   // the smoothed clock shown in the top readout
    val p = ui.projects.firstOrNull { it.id == id }
    if (p == null) { if (ui.loaded) LaunchedEffect(Unit) { onBack() }; return }   // before projects finish loading (after Android restores the app) just wait
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val prefs = remember { ctx.getSharedPreferences("onion_prefs", Context.MODE_PRIVATE) }

    var lyricsMode by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var meterOpen by remember { mutableStateOf(prefs.getBoolean("studio_meters", false)) }
    var mixerOpen by remember { mutableStateOf(false) }
    var cropMode by remember(id) { mutableStateOf(false) }
    var dpPerSec by rememberSaveable { mutableFloatStateOf(52f) }
    var gridOn by remember { mutableStateOf(prefs.getBoolean("studio_grid", false)) }
    var snapOn by remember { mutableStateOf(prefs.getBoolean("studio_snap", false)) }
    var clipMenu by remember { mutableStateOf<ClipAnchor?>(null) }
    var pasteSpot by remember { mutableStateOf<PasteSpot?>(null) }
    // Keep the screen on while a take is recording or the project is playing, so the screen timeout can't stop it.
    val keepAwakeView = LocalView.current
    DisposableEffect(eng.recording, eng.playing) {
        keepAwakeView.keepScreenOn = eng.recording || eng.playing
        onDispose { keepAwakeView.keepScreenOn = false }
    }
    // Clips marked by a long press (no move) for merging. Two of them make Merge active.
    var mergeMarks by remember { mutableStateOf(listOf<String>()) }
    val marks = mergeMarks.filter { mid -> p.tracks.any { it.id == mid } }
    var fadeTool by remember { mutableStateOf<ClipAnchor?>(null) }
    var shiftTrackId by remember { mutableStateOf<String?>(null) }
    var deesserFor by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var fxSheetKey by remember { mutableStateOf<String?>(null) }
    var autoSheetKey by remember { mutableStateOf<String?>(null) }
    var clipboardId by remember { mutableStateOf<String?>(null) }
    var trackMenu by remember { mutableStateOf<Track?>(null) }
    var renameTrack by remember { mutableStateOf<Track?>(null) }
    var removeTrack by remember { mutableStateOf<Track?>(null) }
    var showPolish by remember { mutableStateOf(false) }
    var showChoir by remember { mutableStateOf(false) }
    var rootOrigin by remember { mutableStateOf(Offset.Zero) }
    val hScroll = rememberScrollState()

    val cur = p.tracks.firstOrNull { it.id == ui.selectedTrackId }
    fun voiceTrack(): Track? = p.tracks.firstOrNull { it.id == ui.selectedTrackId && it.kind != TrackKind.Beat }
        ?: p.tracks.firstOrNull { it.kind == TrackKind.Vocal && it.audioFile != null }
    val hasTracks = p.tracks.any { it.audioFile != null }

    // Live waveform while recording, drawn from where the take started. The number of samples follows the engine's clock, not a
    // timer: a delay() loop runs a little slow each turn, which left the wave trailing further behind the playhead the longer a take ran.
    val livePeaks = remember { LivePeaks() }
    var recordFrom by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(eng.recording) {
        livePeaks.clear()
        if (eng.recording) {
            recordFrom = vm.recordStartSec   // exactly where the take began (the playhead), not whatever the position has reached by now
            var added = 0
            while (true) {
                val now = vm.engineState.value
                val due = ((now.positionSec - recordFrom) / LivePeaks.BASE_SEC).toInt()
                while (added < due) { livePeaks.add(now.inputLevel); added++ }
                delay(16)
            }
        }
    }
    // Scrolling the timeline dismisses the clip menu, like the web build.
    LaunchedEffect(clipMenu) {
        if (clipMenu == null) return@LaunchedEffect
        val s0 = hScroll.value
        snapshotFlow { hScroll.value }.first { abs(it - s0) > 28 }
        clipMenu = null
    }
    LaunchedEffect(eng.playing, eng.recording) { if (eng.playing || eng.recording) clipMenu = null }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.importAudio(id, uri, true)
    }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.toggleRecord(id) else vm.notify("Microphone permission is needed to record")
    }
    val calibPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.calibrateMic() else vm.notify("Microphone permission is needed to calibrate")
    }
    fun calibrate() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.calibrateMic()
        else calibPerm.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun record() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.toggleRecord(id)
        else micPerm.launch(Manifest.permission.RECORD_AUDIO)
    }

    val actions = TimelineActions(
        onSelect = { vm.selectTrack(it) },
        onArm = { tid ->
            vm.arm(tid)
            vm.selectTrack(tid)
            if (vm.ui.value.armedTrackId == tid) {
                val t = p.tracks.firstOrNull { it.id == tid }
                vm.ack(if (t?.audioFile == null) "${t?.name ?: "Layer"} armed · ready to record" else "${t.name} armed · the next take replaces it (Undo brings it back)")
            }
        },
        onMute = { vm.toggleMute(id, it) },
        onSolo = { vm.toggleSolo(id, it) },
        onDelete = { removeTrack = it },
        onTrackActions = { vm.selectTrack(it.id); trackMenu = it },
        onAddLayer = {
            val n = p.tracks.count { it.kind != TrackKind.Beat } + 1
            val nid = vm.addTrack(id, "Vocal $n", TrackKind.Vocal)
            if (nid != null) { vm.arm(nid); vm.ack("Layer added · press record") }
        },
        onSeek = { vm.seekTo(it) },
        onClipMark = { t -> mergeMarks = if (t.id in mergeMarks) mergeMarks - t.id else (mergeMarks + t.id).takeLast(2) },
        onCropBegin = { vm.beginClipEditHistory(id) },
        onCropDrag = { edge, sec -> vm.setCropBound(id, edge == CropEdge.Start, (sec * 1000f).toInt(), live = true) },
        onEmptyLongPress = { tid, sec, rect ->
            if (clipboardId == null) vm.notify("Copy a clip first")
            else { clipMenu = null; fadeTool = null; pasteSpot = PasteSpot(tid, sec, rect) }
        },
        onClipTap = { t, rect ->
            vm.selectTrack(t.id)
            if (clipMenu?.trackId == t.id) clipMenu = null
            else { fadeTool = null; clipMenu = ClipAnchor(t.id, rect) }
        },
        onMoveClip = { tid, ms -> vm.setClipOffset(id, tid, ms) },
        onCropClip = { tid, s, e, off -> vm.cropClip(id, tid, s, e, off) },
        onDismissMenu = { clipMenu = null },
        onNotify = { vm.notify(it) },
        onHaptic = { if (ui.hapticsOn) haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
    )

    Box(Modifier.fillMaxSize().onGloballyPositioned { rootOrigin = it.positionInWindow() }) {
        Column(Modifier.fillMaxSize().statusBarsPadding().background(Color.Black)) {
            StudioTopBar(
                lyricsMode = lyricsMode, meterOpen = meterOpen,
                onBack = { vm.stopAll(id); onBack() },
                onMode = { lyricsMode = it },
                onSave = { vm.ack("Project saved") },
                onMeters = { meterOpen = !meterOpen; prefs.edit().putBoolean("studio_meters", meterOpen).apply() },
                onSettings = { settingsOpen = true },
            )
            // Time readout
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    fmtTime(if (eng.playing || eng.recording) readout.sec else eng.positionSec), fontFamily = FontFamily.Monospace, fontSize = 19.sp,
                    color = if (eng.recording) C.Rec else Color.White, fontWeight = FontWeight.Medium,
                )
                if (eng.recording) {
                    Spacer(Modifier.width(14.dp))
                    Text("● REC", color = C.Rec, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (eng.engineName.startsWith("Starting native audio")) {
                Text("Preparing the native audio engine…", color = C.Text2, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            } else if (eng.engineName.startsWith("Audio unavailable")) {
                Text(
                    "Native audio could not start. Recording and playback are disabled so no silent or fake takes are created.",
                    color = C.Danger, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            if (meterOpen) MeterStrip(eng.inputLevel, eng.recording || ui.monitorOn, "${p.musicalKey} ${p.scale} · ${p.bpm} BPM")

            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (lyricsMode) {
                    LyricsPanel(p.lyrics, key = p.id, onCommit = { vm.setLyrics(id, it) })
                } else {
                    StudioTimeline(
                        tracks = p.tracks, selectedId = ui.selectedTrackId, armedId = ui.armedTrackId, eng = eng,
                        dpPerSec = dpPerSec, onZoom = { dpPerSec = it },
                        gridOn = gridOn, snapOn = snapOn, bpm = p.bpm, cropMode = cropMode,
                        cropStartMs = p.cropStartMs, cropEndMs = p.cropEndMs,
                        livePeaks = livePeaks, recordFrom = recordFrom, hScroll = hScroll, actions = actions,
                        mergeMarks = marks.toSet(),
                        readout = readout,
                    )
                }
                // Drawn after the timeline so it sits on top of it. The Merge button exists only while exactly two clips are marked.
                if (marks.size == 2 && !lyricsMode) {
                    MergeBar(
                        onMerge = {
                            vm.mergeClips(id, marks[0], marks[1])
                            mergeMarks = emptyList()
                        },
                        onClear = { mergeMarks = emptyList() },
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
                    )
                }
                if (mixerOpen) {
                    MixerCard(
                        tracks = p.tracks.filter { it.audioFile != null }.distinctBy { it.lane }.let { l -> l.filter { it.kind != TrackKind.Beat } + l.filter { it.kind == TrackKind.Beat } },
                        selectedId = ui.selectedTrackId, monitorOn = ui.monitorOn, recording = eng.recording, level = eng.inputLevel,
                        onMonitor = { vm.toggleMonitor() }, onSelect = { vm.selectTrack(it) },
                        onBeginEdit = { vm.beginClipEditHistory(id) }, onVolume = { tid, v -> vm.setVolumeLive(id, tid, v) },
                        onSolo = { vm.toggleSolo(id, it) },
                        monitorVolume = ui.monitorVolume, onMonitorVolume = { vm.setMonitorVolume(it) },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                    )
                }
            }

            // Editing toolbar
            Row(
                Modifier.fillMaxWidth().height(48.dp).background(Color.Black).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolIcon(Icons.Default.Undo, "Undo", enabled = ui.canUndo) { vm.undo(id) }
                ToolIcon(Icons.Default.Redo, "Redo", enabled = ui.canRedo) { vm.redo(id) }
                ToolIcon(Icons.Default.SkipPrevious, "Play from beginning", bright = true) { vm.playFromStart() }
                ToolIcon(if (eng.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (eng.playing) "Pause tracks" else "Play tracks", bright = true, pressed = eng.playing) { vm.togglePlay() }
                ToolIcon(Icons.Default.Tune, "Mixer: Live and layer volume", bright = true, pressed = mixerOpen) { mixerOpen = !mixerOpen }
                ToolIcon(Icons.Default.Crop, if (cropMode) "Crop is on. Tap to turn off" else "Crop: trim the whole song with the two lines", bright = true, pressed = cropMode) {
                    if (cropMode) { cropMode = false; vm.ack("Crop off") }
                    else if (eng.playing || eng.recording) vm.notify("Stop playback before cropping")
                    else { cropMode = true; clipMenu = null; vm.ack("Crop on: drag the two lines, each one crops every track together. Drag a line back out to restore that part.") }
                }
            }

            StudioDock(
                // The FX page edits the selected track, or the first track when none is selected; the dock shows the same track's effects.
                effects = (p.tracks.firstOrNull { it.id == ui.armedTrackId } ?: cur ?: p.tracks.firstOrNull())?.let { t -> dockItemsFor(t, t.voiceUi(), ui.pendingAuto?.takeIf { it.trackId == t.id }?.key) } ?: emptyList(),
                monitorOn = ui.monitorOn, recording = eng.recording, hasTracks = hasTracks,
                onChip = { key -> if (key == null) onFx() else if (key.startsWith(AUTO_SHEET_PREFIX)) autoSheetKey = key.removePrefix(AUTO_SHEET_PREFIX) else fxSheetKey = key },
                onAddFx = {
                    // The plus always works. Effects live on the layer the next take lands on, so they shape the recording:
                    // the armed layer first, else the selected one; with no vocal layer yet, an empty one is made and armed.
                    val armed = p.tracks.firstOrNull { it.id == ui.armedTrackId && it.kind != TrackKind.Beat }
                    val picked = ui.selectedTrackId?.let { sid -> p.tracks.firstOrNull { it.id == sid } }
                    when {
                        armed != null -> vm.selectTrack(armed.id)
                        picked != null -> Unit
                        p.tracks.none { it.kind != TrackKind.Beat } -> {
                            val nid = vm.addTrack(id, "Vocal 1", TrackKind.Vocal)
                            if (nid != null) { vm.arm(nid); vm.ack("Layer added · effects you add are used for your recording") }
                        }
                        else -> vm.selectTrack((p.tracks.firstOrNull { it.kind != TrackKind.Beat } ?: p.tracks.first()).id)
                    }
                    onFx()
                },
                onMonitor = { vm.toggleMonitor() },
                onRecord = ::record,
                onNext = { if (!hasTracks) vm.notify("Nothing to export yet") else onReview() },
                onAddBeat = { picker.launch("audio/*") },
            )
        }

        // ---- overlays ----
        clipMenu?.let { m ->
            val t = p.tracks.firstOrNull { it.id == m.trackId }
            val rect = m.rect
            if (t != null && rect != null) {
                val idx = p.tracks.indexOfFirst { it.id == t.id }
                val next = p.tracks.getOrNull(idx + 1)
                val isBeat = t.kind == TrackKind.Beat
                val items = buildList {
                    if (abs(t.offsetMs) >= 10) add(MenuItemSpec("Snap to start", Icons.Default.SwapHoriz) { vm.setClipOffset(id, t.id, 0); clipMenu = null })
                    add(MenuItemSpec("Time Shift", Icons.Default.SwapHoriz) { vm.beginClipEditHistory(id); shiftTrackId = t.id; clipMenu = null })
                    add(MenuItemSpec("Fade", Icons.Default.TrendingUp) { fadeTool = ClipAnchor(t.id, rect); clipMenu = null })
                    // The FX page for this clip (it also has the clip's own volume, apart from the layer's).
                    if (!isBeat) add(MenuItemSpec("FX", Icons.Default.GraphicEq) { vm.selectTrack(t.id); clipMenu = null; onFx() })   // beats take no effects, so no FX entry
                    if (windowMs(t) >= 1000) add(MenuItemSpec("Split at playhead", Icons.Default.CallSplit) { vm.splitTrack(id, t.id, (vm.engineState.value.positionSec * 1000f).toInt()); clipMenu = null })
                    add(MenuItemSpec("Copy", Icons.Default.ContentCopy) { clipboardId = t.id; vm.ack("Clip copied"); clipMenu = null })
                    add(MenuItemSpec("Paste at playhead", Icons.Default.ContentPaste) {
                        val src = p.tracks.firstOrNull { it.id == clipboardId }
                        if (src == null) vm.notify("Copy a clip first")
                        else vm.pasteTrackAt(id, src.id, (vm.engineState.value.positionSec * 1000f).toInt(), t.id)
                        clipMenu = null
                    })
                    if (!isBeat) {
                        add(MenuItemSpec("De-esser", Icons.Default.AutoFixHigh) {
                            vm.beginClipEditHistory(id)
                            val current = t.effects["deesser"]
                            if (current?.preset == null) vm.applyPreset(id, t.id, "deesser", "Soft S control")
                            val start = current?.amount ?: 15
                            vm.setEffectAmount(id, t.id, "deesser", start)
                            deesserFor = t.id to start
                            clipMenu = null
                        })
                    }
                    add(MenuItemSpec("More…", Icons.Default.MoreHoriz) { trackMenu = t; clipMenu = null })
                    add(MenuItemSpec("Remove", Icons.Default.Delete, danger = true) { vm.removeClip(id, t.id); vm.ack("Clip removed"); clipMenu = null })
                }
                ClipMenuOverlay(items, rect, rootOrigin, showPro = ui.proPlan == null, onDismiss = { clipMenu = null })
            }
        }
        pasteSpot?.let { s ->
            val src = p.tracks.firstOrNull { it.id == clipboardId }
            ClipMenuOverlay(
                listOf(MenuItemSpec("Paste here", Icons.Default.ContentPaste) {
                    if (src == null) vm.notify("Copy a clip first")
                    else vm.pasteTrackAt(id, src.id, (s.sec * 1000f).toInt(), s.trackId)
                    pasteSpot = null
                }),
                s.rect, rootOrigin, showPro = false, onDismiss = { pasteSpot = null },
            )
        }
        fadeTool?.let { f ->
            val t = p.tracks.firstOrNull { it.id == f.trackId }
            if (t != null) FadePanelOverlay(
                track = t, anchor = f.rect, rootOrigin = rootOrigin,
                onBegin = { vm.beginClipEditHistory(id) },
                onChange = { a, b -> vm.setClipFadesLive(id, t.id, a, b) },
                onDone = { fadeTool = null },
            )
        }
    }

    // ---- sheets and dialogs ----
    voiceTrack()?.let { vt ->
        if (showPolish) PolishDialog(vm, id, vt) { showPolish = false }
        if (showChoir) ChoirDialog(vm, id, vt, if (ui.planKnown) layerRoom(p.tracks, ui.proPlan != null) else null) { showChoir = false }
    }
    ui.vocalBusy?.let { msg ->
        AlertDialog(onDismissRequest = {}, containerColor = C.Surface2, title = { Text(msg, color = C.Text) },
            text = {
                val prog = ui.vocalProgress
                if (prog != null) LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth(), color = C.Accent)
                else LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.Accent)
            },
            confirmButton = { TextButton(onClick = { vm.cancelVocal() }) { Text("Cancel", color = C.Accent) } })
    }
    trackMenu?.let { t ->
        ActionSheet(t.name, listOf(
            SheetAction("Effects", Icons.Default.GraphicEq) { vm.selectTrack(t.id); onFx() },
            SheetAction("Polish voice", Icons.Default.AutoFixHigh) { vm.selectTrack(t.id); if (t.kind == TrackKind.Beat) vm.notify("Select a vocal take first") else showPolish = true },
            SheetAction("Choir / harmonies", Icons.Default.Layers) { vm.selectTrack(t.id); if (t.kind == TrackKind.Beat) vm.notify("Select a vocal take first") else showChoir = true },
            SheetAction("Rename", Icons.Default.Edit) { renameTrack = t },
            SheetAction("Duplicate", Icons.Default.ContentCopy) { vm.duplicateTrack(id, t.id) },
            SheetAction("Move track up", Icons.Default.KeyboardArrowUp) { vm.moveTrack(id, t.id, -1) },
            SheetAction("Move track down", Icons.Default.KeyboardArrowDown) { vm.moveTrack(id, t.id, 1) },
            SheetAction("Reset trim and fades", Icons.Default.RestartAlt) { vm.setClipEdits(id, t.id, 0, 0, 0, 0) },
            SheetAction("Reset mix & effects", Icons.Default.RestartAlt) { vm.resetTrackEffects(id, t.id) },
            SheetAction("Delete track", Icons.Default.Delete, danger = true) { removeTrack = t },
        )) { trackMenu = null }
    }
    renameTrack?.let { t -> TextPromptDialog("Rename track", t.name, onDismiss = { renameTrack = null }) { vm.renameTrack(id, t.id, it) } }
    removeTrack?.let { t -> ConfirmDialog("Delete “${t.name}”?", "The take is removed from this project. You can bring it back with Undo.", "Delete", { removeTrack = null }) { vm.removeTrack(id, t.id) } }
    shiftTrackId?.let { tid ->
        p.tracks.firstOrNull { it.id == tid }?.let { t ->
            TimeShiftSheet(t, onChange = { ms -> vm.setClipOffsetLive(id, t.id, ms) }, onDone = { shiftTrackId = null })
        }
    }
    deesserFor?.let { (tid, start) ->
        StrengthSheet(
            title = "De-esser", subtitle = "Softens sharp S and T sounds. Changes apply while you drag.",
            initial = start, live = true, confirmLabel = "Done",
            onChange = { v -> vm.setEffectAmountLive(id, tid, "deesser", v) }, onConfirm = {},
            onDismiss = { deesserFor = null },
        )
    }
    autoSheetKey?.let { key ->
        val t = cur ?: p.tracks.firstOrNull()
        val tool = autoTool(key)
        val now = t?.let { tr -> ui.pendingAuto?.takeIf { it.trackId == tr.id && it.key == key }?.strength ?: autoStrengthOf(tr, key) }
        if (t != null && tool != null && now != null) {
            AutoStrengthSheet(
                tool = tool, trackName = t.name, strength = now, showPro = ui.proPlan == null,
                onChange = { vm.setAutoFade(id, t.id, it, history = false) },
                onBegin = { vm.beginClipEditHistory(id) },
                busy = ui.vocalBusy != null,
                onApply = { vm.applyAuto(id, t.id, key, it) },
                onRemove = { vm.removeAuto(id, t.id, key); autoSheetKey = null },
                onMore = { autoSheetKey = null; onFx() },
                onDismiss = { autoSheetKey = null },
            )
        }
    }
    fxSheetKey?.let { key ->
        val t = cur
        val def = EFFECTS.firstOrNull { it.key == key }
        if (t != null && def != null) {
            val st = t.effects[key] ?: EffectState()
            EffectStrengthSheet(
                def, t, st.amount, st.preset,
                onAmount = { vm.setEffectAmount(id, t.id, key, it) },
                onPreset = { vm.applyPreset(id, t.id, key, it) },
                onRemove = { vm.toggleEffect(id, t.id, key); fxSheetKey = null },
                onMore = { fxSheetKey = null; onFx() },
                onDismiss = { fxSheetKey = null },
            )
        }
    }
    if (settingsOpen) StudioSettingsSheet(
        project = p, metronomeOn = ui.metronomeOn, latencyMs = ui.latencyMs, calibrating = ui.calibrating,
        gridOn = gridOn, snapOn = snapOn,
        onBpm = { vm.setBpm(id, it) }, onKey = { k, s -> vm.setKey(id, k, s) }, keyBlend = ui.keyBlend, onKeyBlend = { vm.setKeyBlend(it) },
        onGrid = { gridOn = it; prefs.edit().putBoolean("studio_grid", it).apply() },
        onSnap = { snapOn = it; prefs.edit().putBoolean("studio_snap", it).apply() },
        onMetronome = { vm.toggleMetronome() }, onCalibrate = { calibrate() }, onResetCalibration = { vm.resetCalibration() },
        onSaved = onSaved, onResetAll = { vm.resetAllTracks(id) }, onDismiss = { settingsOpen = false },
    )
}

@Composable
private fun StudioTopBar(
    lyricsMode: Boolean, meterOpen: Boolean,
    onBack: () -> Unit, onMode: (Boolean) -> Unit, onSave: () -> Unit, onMeters: () -> Unit, onSettings: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to projects", tint = Color.White) }
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.width(188.dp).height(44.dp).clip(RoundedCornerShape(40.dp)).background(Color(0xFF101012)).padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModeTab("Lyrics", Icons.Default.Edit, lyricsMode, Modifier.weight(1f)) { onMode(true) }
            ModeTab("Studio", Icons.Default.GraphicEq, !lyricsMode, Modifier.weight(1f)) { onMode(false) }
        }
        Spacer(Modifier.weight(1f))
        IconButton(onSave) { Icon(Icons.Default.Save, "Save project", tint = Color.White) }
        IconButton(onMeters) { Icon(Icons.Default.ShowChart, "Level meters and key", tint = if (meterOpen) ModeActiveFg else Color.White) }
        IconButton(onSettings) { Icon(Icons.Default.Settings, "Studio settings", tint = Color.White) }
    }
}

@Composable
private fun ModeTab(label: String, icon: ImageVector, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.height(38.dp).clip(RoundedCornerShape(30.dp)).background(if (active) ModeActiveBg else Color.Transparent).clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (active) ModeActiveFg else Color.White, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, color = if (active) ModeActiveFg else Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MeterStrip(level: Float, live: Boolean, key: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("INPUT", color = C.Text3, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(99.dp)).background(C.Surface3)) {
            Box(Modifier.fillMaxWidth(if (live) level.coerceIn(0f, 1f) else 0f).height(6.dp).background(MeterGreen))
        }
        Spacer(Modifier.width(10.dp))
        Text(key, color = C.Text2, fontSize = 11.sp)
    }
}

private val MeterGreen = Color(0xFF3ECF8E)

@Composable
private fun ToolIcon(icon: ImageVector, desc: String, enabled: Boolean = true, bright: Boolean = false, pressed: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(42.dp).clip(CircleShape).background(if (pressed) Color(0xFF2A1830) else Color.Transparent).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, desc, tint = when { pressed -> ModeActiveFg; !enabled -> Color(0xFF454549); bright -> Color(0xFFEEEEEE); else -> Color(0xFF8A8A90) }, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun LyricsPanel(text: String, key: String, onCommit: (String) -> Unit) {
    var value by remember(key) { mutableStateOf(text) }
    val latest by rememberUpdatedState(value)
    val committed = remember(key) { mutableStateOf(text) }
    LaunchedEffect(value) {
        delay(600)
        if (value != committed.value) { committed.value = value; onCommit(value) }
    }
    DisposableEffect(key) { onDispose { if (latest != committed.value) onCommit(latest) } }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Lyrics Studio", color = C.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text("Write and follow along while recording", color = C.Text3, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value, { value = it }, Modifier.fillMaxSize(),
            placeholder = { Text("Verse 1…\n\nChorus…\n\nVerse 2…", color = C.Text3) },
        )
    }
}

private fun fxIcon(key: String): ImageVector = when (key) {
    "reverb", "spring" -> Icons.Default.BlurOn
    "echo" -> Icons.Default.Repeat
    "eq", "highpass" -> Icons.Default.Tune
    "compressor", "parallel", "limiter" -> Icons.Default.Compress
    "bass" -> Icons.Default.Speaker
    "chorus", "stereo", "autopan" -> Icons.Default.Layers
    "pitch", "voiceHigh", "voiceBaby", "voiceBehind" -> Icons.Default.GraphicEq
    "gate", "deesser" -> Icons.Default.Equalizer
    else -> Icons.Default.AutoAwesome
}

/** Dock items whose [DockItem.sheetKey] starts with this open an Auto tool's strength sheet instead of an effect's. */
private const val AUTO_SHEET_PREFIX = "auto:"

private fun autoIcon(key: String): ImageVector = when (key) {
    "autoClean" -> Icons.Default.AutoFixHigh
    "denoise" -> Icons.Default.GraphicEq
    "autoKey" -> Icons.Default.Tune
    "phoneMic" -> Icons.Default.Mic
    "repair" -> Icons.Default.Build
    "autoLevel" -> Icons.Default.Equalizer
    "autoFade" -> Icons.Default.TrendingUp
    else -> Icons.Default.AutoAwesome
}

/** One icon in the dock: a card, a voice setting or a single effect that is on for the track. [sheetKey] is the effect its strength sheet edits (null = open the FX page). */
private class DockItem(val label: String, val sheetKey: String?, val icon: ImageVector)

private val DOCK_CARDS: List<PhoneProCard> =
    FX_SECTIONS.flatMap { it.chips }.mapNotNull { (it.act as? FxAct.Card)?.card }

/** What the dock shows for a track: the cards that are on (by their own names), the voice chips, then any other effect that is on (by its preset name). */
private fun dockItemsFor(t: Track, voice: VoiceUi?, pendingKey: String?): List<DockItem> {
    val out = ArrayList<DockItem>()
    val claimed = HashSet<String>()
    for (c in DOCK_CARDS) {
        if (!chainStillActive(t, c)) continue
        if (c.levels.isNotEmpty() && c.levels.keys.all { it in claimed }) continue
        if (c.levels.any { (k, v) -> t.effects[k]?.amount != v }) continue          // edited since: the effects show on their own
        claimed += c.levels.keys
        out += DockItem(c.name, c.levels.keys.firstOrNull(), c.levels.keys.firstOrNull()?.let(::fxIcon) ?: Icons.Default.Layers)
    }
    voice?.tuneLabel?.let { out += DockItem(it, null, fxIcon("pitch")) }
    voice?.shiftLabel?.let { out += DockItem(it, null, fxIcon("pitch")) }
    // The FX page's Auto tools that are on for this take; each opens its own strength sheet.
    for (tool in AUTO_TOOLS) if (tool.key == pendingKey || autoStrengthOf(t, tool.key) != null) out += DockItem(tool.name, AUTO_SHEET_PREFIX + tool.key, autoIcon(tool.key))
    for (d in EFFECTS) {
        val st = t.effects[d.key]
        if (st?.enabled == true && d.key !in claimed) out += DockItem(if (d.key == "autopan" && st.preset?.startsWith(AUTOPAN_PREFIX) == true) "Panning" else st.preset ?: d.name, d.key, fxIcon(d.key))
    }
    return out
}

/** The rounded dock: FX, Monitor, the big record button and the next step, with this track's effect icons underneath. */
@Composable
private fun StudioDock(
    effects: List<DockItem>, monitorOn: Boolean, recording: Boolean, hasTracks: Boolean,
    onChip: (String?) -> Unit, onAddFx: () -> Unit, onMonitor: () -> Unit,
    onRecord: () -> Unit, onNext: () -> Unit, onAddBeat: () -> Unit,
) {
    val shape = RoundedCornerShape(30.dp)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(top = 4.dp).padding(bottom = 12.dp)
            .clip(shape).background(Color(0xFF0A0A0C)).border(1.dp, Color(0xFF232327), shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            DockButton(Icons.Default.Headphones, "Monitor", monitorOn, onMonitor)
            Box(
                Modifier.size(72.dp).border(3.dp, Color.White, CircleShape).clip(CircleShape).clickable(onClick = onRecord).padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(if (recording) 40.dp else 54.dp).clip(if (recording) RoundedCornerShape(10.dp) else CircleShape).background(Color(0xFFF10B08)))
            }
            when {
                recording -> Column(Modifier.width(60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Stop", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(2.dp))
                    NextCircle(Icons.Default.Pause, "Stop recording", onRecord)
                }
                hasTracks -> Box(Modifier.width(60.dp), contentAlignment = Alignment.Center) { NextCircle(Icons.AutoMirrored.Filled.ArrowForward, "Export track and review", onNext) }
                else -> Column(Modifier.width(60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Add Beat", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.size(44.dp).clip(CircleShape).background(Color.White).clickable(onClick = onAddBeat), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Add, "Add beat", tint = Color.Black, modifier = Modifier.size(26.dp))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Added effects first (icon with its name underneath), then the plus button to add another. With none yet: plus, then the hint.
            if (effects.isEmpty()) {
                Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF151518)).border(1.dp, Color(0xFF2B2B31), RoundedCornerShape(12.dp)).clickable(onClick = onAddFx),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Default.Add, "Add effect", tint = Color(0xFFDDDDE2), modifier = Modifier.size(20.dp)) }
                Text("Turn on Monitor to hear your effects. They are used for your recording", color = C.Text2, fontSize = 12.sp, maxLines = 1)
            }
            effects.forEach { d ->
                Column(
                    Modifier.width(64.dp).clip(RoundedCornerShape(10.dp)).clickable { onChip(d.sheetKey) }.padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF2A1830)).border(1.dp, ModeActiveFg.copy(alpha = .6f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) { Icon(d.icon, d.label, tint = ModeActiveFg, modifier = Modifier.size(22.dp)) }
                    Text(d.label, color = C.Text2, fontSize = 10.sp, lineHeight = 11.sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = TextOverflow.Ellipsis)
                }
            }
            if (effects.isNotEmpty()) {
                Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF151518)).border(1.dp, Color(0xFF2B2B31), RoundedCornerShape(12.dp)).clickable(onClick = onAddFx),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Default.Add, "Add effect", tint = Color(0xFFDDDDE2), modifier = Modifier.size(20.dp)) }
            }
        }
    }
}

@Composable
private fun NextCircle(icon: ImageVector, desc: String, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).background(StudioPurple).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = Color(0xFF1A0A1F), modifier = Modifier.size(26.dp))
    }
}

@Composable
private fun DockButton(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.width(60.dp).clip(RoundedCornerShape(16.dp)).background(if (active) Color(0xFF2A1830) else Color.Transparent).clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, tint = if (active) ModeActiveFg else Color.White, modifier = Modifier.size(28.dp))
        Text(label, color = if (active) ModeActiveFg else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

/** Appears only when exactly two clips are marked for merging: Merge joins them, Clear drops the marks. */
@Composable
private fun MergeBar(onMerge: () -> Unit, onClear: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xF01C1C22))
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("2 clips selected", color = Color(0xFFDDDDE2), fontSize = 12.sp)
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier.clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFFFC857))
                .clickable(onClick = onMerge)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text("Merge", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(4.dp))
        Box(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClear).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text("Clear", color = Color(0xFFB0B0B8), fontSize = 12.sp)
        }
    }
}
