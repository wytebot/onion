package com.dfox.onion.ui.studio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dfox.onion.audio.EngineState
import com.dfox.onion.data.Track
import com.dfox.onion.data.TrackKind
import com.dfox.onion.ui.theme.OnionColors as C
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

val StudioPurple = Color(0xFFD27FDD)
private val PlayheadWhite = Color.White
private val InfoW = 104.dp
private val RowH = 76.dp
private val HandleInset = 8.dp
private val SelectedRow = Color(0x47793886)

/** Length of the audible part of a clip after Crop, in ms. */
fun windowMs(t: Track): Int = ((t.durationSec * 1000f).toInt() - t.trimStartMs - t.trimEndMs).coerceAtLeast(0)

enum class DragKind { Lift, CropStart, CropEnd }

/** One finger gesture on a clip: long-press-and-drag to move it, or a crop handle. [viewX] is the finger's x in the lane viewport. */
@Stable
class ActiveDrag(val kind: DragKind, val base: Track, val downContentX: Float) {
    var viewX by mutableFloatStateOf(0f)
    var moved by mutableStateOf(false)
    val trackId: String get() = base.id
}

/** The clip as it would look if the finger lifted now. Crop moves the start together with the trim, so audio stays in place. */
fun previewTrack(d: ActiveDrag, scrollPx: Float, ppsPx: Float, snapSec: (Float) -> Float, canRestore: Boolean): Track {
    val b = d.base
    val dxMs = (((d.viewX + scrollPx) - d.downContentX) / ppsPx * 1000f).toInt()
    val maxMs = (b.durationSec * 1000f).toInt()
    return when (d.kind) {
        DragKind.Lift -> {
            val off = (snapSec((b.offsetMs + dxMs) / 1000f) * 1000f).roundToInt()
            b.copy(offsetMs = off.coerceIn(-2000, 600_000))
        }
        DragKind.CropStart -> {
            val lo = if (canRestore) 0 else b.trimStartMs
            val hi = (maxMs - b.trimEndMs - 50).coerceAtLeast(lo)
            // A clip that starts before 0 has an inaudible head: the handle sits at the visible edge (x = 0), so the first drag
            // first drops that hidden head (audio stays exactly where it is) and then trims from the visible edge.
            val hidden = (-b.offsetMs).coerceAtLeast(0)
            val s = (b.trimStartMs + hidden + dxMs).coerceIn(lo, hi)
            b.copy(trimStartMs = s, offsetMs = (b.offsetMs + (s - b.trimStartMs)).coerceAtLeast(-2000))
        }
        DragKind.CropEnd -> {
            val lo = if (canRestore) 0 else b.trimEndMs
            val hi = (maxMs - b.trimStartMs - 50).coerceAtLeast(lo)
            b.copy(trimEndMs = (b.trimEndMs - dxMs).coerceIn(lo, hi))
        }
    }
}

@Stable
class TimelineActions(
    val onSelect: (String) -> Unit,
    val onArm: (String) -> Unit,
    val onMute: (String) -> Unit,
    val onSolo: (String) -> Unit,
    val onDelete: (Track) -> Unit,
    val onTrackActions: (Track) -> Unit,
    val onAddLayer: () -> Unit,
    val onSeek: (Float) -> Unit,
    val onClipTap: (Track, Rect) -> Unit,
    val onMoveClip: (String, Int) -> Unit,
    val onCropClip: (String, Int, Int, Int) -> Unit,
    val onDismissMenu: () -> Unit,
    val onNotify: (String) -> Unit,
    val onHaptic: () -> Unit,
)

private class Metrics(
    val ppsPx: Float,
    val dpPerSec: Float,
    val live: Boolean,
    val cropMode: Boolean,
    val snapOn: Boolean,
    val gridOn: Boolean,
    val bpm: Int,
    val selectedId: String?,
    val armedId: String?,
    val hScroll: ScrollState,
    val viewportPx: Float,
) {
    fun snapSec(sec: Float): Float {
        if (!snapOn) return sec
        val q = 60f / bpm.coerceAtLeast(1) / 4f
        return (sec / q).roundToInt() * q
    }
}

/**
 * The studio timeline, ported from the web build: a fixed 104 dp track-info column, a ruler, clips with real waveforms,
 * a white playhead you can drag by its knob, pinch to zoom, tap the ruler or an empty lane to move the playhead, tap a
 * clip for its menu, long-press a clip and drag to move it (the view scrolls when you reach an edge) and drag the white
 * handles of the selected clip (or every clip in Crop mode) to trim it.
 */
@Composable
fun StudioTimeline(
    tracks: List<Track>,
    selectedId: String?,
    armedId: String?,
    eng: EngineState,
    dpPerSec: Float,
    onZoom: (Float) -> Unit,
    gridOn: Boolean,
    snapOn: Boolean,
    bpm: Int,
    cropMode: Boolean,
    livePeaks: LivePeaks,
    recordFrom: Float,
    hScroll: ScrollState,
    actions: TimelineActions,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val ppsPx = with(density) { dpPerSec.dp.toPx() }
    val infoPx = with(density) { InfoW.toPx() }
    val live = eng.playing || eng.recording
    val ordered = remember(tracks) { tracks.filter { it.kind != TrackKind.Beat } + tracks.filter { it.kind == TrackKind.Beat } }
    val maxEnd = ordered.maxOfOrNull { (it.offsetMs + windowMs(it)) / 1000f } ?: 0f
    val lenSec = max(10f, ceil(max(maxEnd, if (live) eng.positionSec else 0f) / 5f) * 5f)
    val widthDp = max(560f, (lenSec + 20f) * dpPerSec)
    var drag by remember { mutableStateOf<ActiveDrag?>(null) }
    var headOverride by remember { mutableStateOf<Float?>(null) }
    var anchorPx by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val zoomNow by rememberUpdatedState(dpPerSec)
    val onZoomNow by rememberUpdatedState(onZoom)

    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black)) {
        val vwPx = (constraints.maxWidth - infoPx).coerceAtLeast(60f)
        val m = Metrics(ppsPx, dpPerSec, live, cropMode, snapOn, gridOn, bpm, selectedId, armedId, hScroll, vwPx)

        // While playing or recording the tracks scroll under the playhead so it stays where it was; stopped, it just marks the spot.
        LaunchedEffect(live) { if (live) anchorPx = (eng.positionSec * ppsPx - hScroll.value).coerceIn(0f, vwPx) }
        LaunchedEffect(eng.positionSec, live, ppsPx, vwPx) {
            if (live) {
                val a = anchorPx.coerceIn(min(vwPx * .35f, with(density) { 140.dp.toPx() }), vwPx * .6f)
                hScroll.scrollTo(max(0f, eng.positionSec * ppsPx - a).toInt())
            }
        }
        // Zooming keeps the playhead where it is on screen.
        LaunchedEffect(ppsPx) {
            if (!live) hScroll.scrollTo(max(0f, eng.positionSec * ppsPx - anchorPx).toInt())
        }
        val posNow by rememberUpdatedState(eng.positionSec)
        LaunchedEffect(live, ppsPx, vwPx) {
            if (!live) snapshotFlow { hScroll.value }.collect { anchorPx = (posNow * ppsPx - it).coerceIn(0f, vwPx) }
        }
        // Holding a lifted clip or a crop handle near the left/right edge scrolls the timeline, faster the closer the finger is.
        LaunchedEffect(drag) {
            val d = drag ?: return@LaunchedEffect
            val zone = with(density) { 48.dp.toPx() }
            while (true) {
                val x = d.viewX
                var v = 0f
                if (d.moved) {
                    if (x < zone) v = -min(1f, (zone - x) / zone) * 14f
                    else if (x > vwPx - zone) v = min(1f, (x - (vwPx - zone)) / zone) * 14f
                }
                if (v != 0f) hScroll.scrollBy(v)
                delay(16)
            }
        }

        Column(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    do {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        if (ev.changes.count { it.pressed } >= 2) {
                            val z = ev.calculateZoom()
                            if (z != 1f) {
                                onZoomNow((zoomNow * z).coerceIn(20f, 120f))
                                ev.changes.forEach { it.consume() }
                            }
                        }
                    } while (ev.changes.any { it.pressed })
                }
            }
        ) {
            Ruler(m, widthDp, lenSec, actions.onSeek)
            val vScroll = rememberScrollState()
            Column(Modifier.weight(1f).verticalScroll(vScroll)) {
                AddLayerRow(actions.onAddLayer)
                // The take lands after the last non-beat layer, so the live row sits exactly there: on stop it turns into that
                // layer's row without anything above it changing height, and the list doesn't jump.
                val liveAt = ordered.indexOfLast { it.kind != TrackKind.Beat } + 1
                ordered.forEachIndexed { i, t ->
                    if (i == liveAt && eng.recording) LiveRow(m, widthDp, livePeaks, recordFrom)
                    TrackRow(
                        t = t, m = m, widthDp = widthDp, peaksKey = t.audioFile,
                        active = drag, setDrag = { drag = it }, actions = actions,
                    )
                }
                if (liveAt >= ordered.size && eng.recording) LiveRow(m, widthDp, livePeaks, recordFrom)
                Spacer(Modifier.height(24.dp))
            }
        }

        // Playhead: a white line with a knob. Only the knob takes touches, so clips under the line stay tappable.
        val headSec = headOverride ?: eng.positionSec
        val knobW = 40.dp
        Box(
            Modifier
                .offset { IntOffset((infoPx + (headSec * ppsPx - hScroll.value).coerceIn(0f, vwPx) - knobW.toPx() / 2f).roundToInt(), 0) }
                .width(knobW).fillMaxHeight()
        ) {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 9.dp).width(2.dp).fillMaxHeight().background(PlayheadWhite))
            Box(
                Modifier.align(Alignment.TopCenter).size(knobW, 30.dp).pointerInput(live, ppsPx, vwPx, snapOn, bpm) {
                    if (live) return@pointerInput
                    var viewX = 0f
                    detectDragGestures(
                        onDragStart = {
                            viewX = (eng.positionSec * ppsPx - hScroll.value).coerceIn(0f, vwPx)
                            headOverride = eng.positionSec
                        },
                        onDragEnd = { headOverride = null },
                        onDragCancel = { headOverride = null },
                        onDrag = { change, amount ->
                            change.consume()
                            viewX = (viewX + amount.x).coerceIn(0f, vwPx)
                            if (viewX < 28f && hScroll.value > 0) scope.launch { hScroll.scrollBy(-16f) }
                            else if (viewX > vwPx - 28f) scope.launch { hScroll.scrollBy(16f) }
                            val sec = m.snapSec(((viewX + hScroll.value) / ppsPx)).coerceAtLeast(0f)
                            headOverride = sec
                            actions.onSeek(sec)
                        },
                    )
                },
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(Modifier.size(15.dp).clip(CircleShape).background(PlayheadWhite))
            }
        }
    }
}

@Composable
private fun Ruler(m: Metrics, widthDp: Float, lenSec: Float, onSeek: (Float) -> Unit) {
    val tick = if (lenSec <= 40f) 5 else if (lenSec <= 120f) 15 else 30
    Row(Modifier.fillMaxWidth().height(30.dp)) {
        Spacer(Modifier.width(InfoW))
        Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(m.hScroll, enabled = false)) {
            Box(
                Modifier.width(widthDp.dp).fillMaxHeight().pointerInput(m.ppsPx, m.live, m.snapOn, m.bpm) {
                    detectTapGestures { pos -> if (!m.live) onSeek(m.snapSec(pos.x / m.ppsPx).coerceAtLeast(0f)) }
                }
            ) {
                var s = 0
                while (s <= lenSec + 20f) {
                    val sec = s
                    Row(Modifier.offset(x = (sec * m.dpPerSec).dp).fillMaxHeight()) {
                        Box(Modifier.width(1.dp).fillMaxHeight().background(Color(0xFF56565B)))
                        Text(
                            "%02d:%02d".format(sec / 60, sec % 60), color = Color(0xFFA5A5AA), fontSize = 10.sp,
                            modifier = Modifier.padding(start = 4.dp, top = 14.dp), maxLines = 1,
                        )
                    }
                    s += tick
                }
            }
        }
    }
}

@Composable
private fun AddLayerRow(onAdd: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(54.dp)) {
        Row(
            Modifier.padding(start = 10.dp).align(Alignment.CenterStart).height(34.dp)
                .drawBehind {
                    drawRoundRect(
                        StudioPurple.copy(alpha = .75f),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
                        style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
                    )
                }
                .clip(RoundedCornerShape(12.dp)).clickable(onClick = onAdd).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Default.Add, "Add layer", tint = Color(0xFFDDDDDD), modifier = Modifier.size(18.dp))
            Text("Add layer", color = Color(0xFFDDDDDD), fontSize = 13.sp, maxLines = 1)
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun LiveRow(m: Metrics, widthDp: Float, peaks: LivePeaks, recordFrom: Float) {
    val bring = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    LaunchedEffect(Unit) { bring.bringIntoView() }          // recording started: make sure the row being recorded is on screen
    Row(Modifier.fillMaxWidth().height(RowH).bringIntoViewRequester(bring)) {
        Row(Modifier.width(InfoW).fillMaxHeight().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Mic, null, tint = C.Danger, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Recording", color = C.Danger, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(m.hScroll, enabled = false)) {
            Canvas(Modifier.width(widthDp.dp).fillMaxHeight()) {
                val h = size.height
                val mid = h / 2f
                val x0 = recordFrom * m.ppsPx
                peaks.version                                  // subscribe this draw to new samples
                val secPerPeak = peaks.secPerPeak
                val x1 = x0 + peaks.size * secPerPeak * m.ppsPx
                drawRect(Color(0x29FF3B30), Offset(x0, 6.dp.toPx()), Size(max(0f, x1 - x0), h - 12.dp.toPx()))
                val step = max(2.dp.toPx(), 2f)
                var x = max(x0, m.hScroll.value - step)
                while (peaks.size > 0 && x < x1 && x < m.hScroll.value + m.viewportPx + step) {
                    val i = (((x - x0) / m.ppsPx) / secPerPeak).toInt().coerceIn(0, peaks.size - 1)
                    val j = (((x - x0 + step) / m.ppsPx) / secPerPeak).toInt().coerceIn(i, peaks.size - 1)
                    var pk = 0f
                    for (k in i..j) if (peaks[k] > pk) pk = peaks[k]
                    val bh = (min(1f, pk * 2.6f) * (h - 22.dp.toPx())).coerceAtLeast(1.5f)
                    drawRect(Color(0xFFFF3B30), Offset(x, mid - bh / 2f), Size(step * .68f, bh))
                    x += step
                }
            }
        }
    }
}

private fun kindIcon(k: TrackKind) = when (k) {
    TrackKind.Beat -> Icons.Default.MusicNote
    TrackKind.Choir -> Icons.Default.Layers
    else -> Icons.Default.Mic
}

@Composable
private fun TrackRow(
    t: Track, m: Metrics, widthDp: Float, peaksKey: String?,
    active: ActiveDrag?, setDrag: (ActiveDrag?) -> Unit, actions: TimelineActions,
) {
    val selected = m.selectedId == t.id
    val armed = m.armedId == t.id
    val color = C.TrackColors[t.colorIndex % C.TrackColors.size]
    Row(
        Modifier.fillMaxWidth().height(RowH)
            .background(if (selected) SelectedRow else Color.Black)
            .drawBehind { if (selected) drawRect(StudioPurple, size = Size(3.dp.toPx(), size.height)) }
    ) {
        // Track info: icon, tag, delete and mute. Tap name = arm for recording, long-press = more actions.
        Column(
            Modifier.width(InfoW).fillMaxHeight().background(Color.Black)
                .pointerInput(t.id) { detectTapGestures(onTap = { actions.onSelect(t.id) }, onLongPress = { actions.onTrackActions(t) }) }
                .padding(start = 9.dp, end = 3.dp, top = 6.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(kindIcon(t.kind), null, tint = color, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    if (armed) "R" else if (t.kind == TrackKind.Beat) "–" else "V",
                    color = if (armed) C.Rec else color.copy(alpha = .9f), fontSize = 10.sp, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(30.dp).clip(CircleShape).clickable { actions.onDelete(t) }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Delete, "Delete ${t.name}", tint = Color(0xFFB0B0B8), modifier = Modifier.size(15.dp))
                }
            }
            Text(
                t.name, color = if (armed) C.Rec else color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))
                    .clickable { if (t.kind != TrackKind.Beat) actions.onArm(t.id) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(Color(0xFF16161A)).clickable { actions.onMute(t.id) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (t.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, if (t.muted) "Unmute ${t.name}" else "Mute ${t.name}",
                        tint = if (t.muted) C.Danger else Color(0xFFDDDDE2), modifier = Modifier.size(17.dp),
                    )
                }
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(if (t.solo) StudioPurple else Color(0xFF16161A)).clickable { actions.onSolo(t.id) }
                        .semantics { contentDescription = if (t.solo) "Unsolo ${t.name}" else "Solo ${t.name}" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("S", color = if (t.solo) Color.Black else Color(0xFFDDDDE2), fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(m.hScroll)) {
            Lane(t, m, widthDp, peaksKey, active, setDrag, actions, color)
        }
    }
}

@Composable
private fun Lane(
    t: Track, m: Metrics, widthDp: Float, peaksKey: String?,
    active: ActiveDrag?, setDrag: (ActiveDrag?) -> Unit, actions: TimelineActions, color: Color,
) {
    val peaks = rememberPeaks(peaksKey)
    val tRef by rememberUpdatedState(t)
    val mRef by rememberUpdatedState(m)
    val actionsRef by rememberUpdatedState(actions)
    val setDragRef by rememberUpdatedState(setDrag)
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val d = active?.takeIf { it.trackId == t.id }
    val eff = if (d != null) previewTrack(d, m.hScroll.value.toFloat(), m.ppsPx, m::snapSec, m.cropMode) else t
    val selected = m.selectedId == t.id
    val hasClip = eff.audioFile != null && windowMs(eff) > 0
    val clipLeftDp = (eff.offsetMs / 1000f * m.dpPerSec).dp
    val clipWidthDp = max(2f, windowMs(eff) / 1000f * m.dpPerSec).dp
    val lifted = d?.kind == DragKind.Lift
    val showHandles = hasClip && !m.live && (selected || m.cropMode)

    Box(
        Modifier.width(widthDp.dp).fillMaxHeight().clipToBounds()
            .onGloballyPositioned { coords = it }
            .drawBehind {
                if (m.gridOn) {
                    val beat = m.ppsPx * 60f / m.bpm.coerceAtLeast(1)
                    if (beat >= 6f) {
                        var x = max(0f, m.hScroll.value - beat)
                        x -= x % beat
                        var n = (x / beat).roundToInt()
                        while (x < m.hScroll.value + m.viewportPx + beat) {
                            drawRect(Color.White.copy(alpha = if (n % 4 == 0) .10f else .045f), Offset(x, 0f), Size(1f, size.height))
                            x += beat; n++
                        }
                    }
                }
            }
            .pointerInput(t.id) {
                awaitEachGesture {
                    val c = mRef
                    val tr = tRef
                    val act = actionsRef
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val x0 = down.position.x
                    val slop = 26.dp.toPx()
                    val left = tr.offsetMs / 1000f * c.ppsPx
                    val handleLeft = max(left, HandleInset.toPx())      // a clip starting before 0 keeps a reachable start handle on screen
                    val right = left + windowMs(tr) / 1000f * c.ppsPx
                    val clip = tr.audioFile != null && right > left
                    val canTrim = clip && !c.live && (c.cropMode || c.selectedId == tr.id)
                    val dl = abs(x0 - handleLeft)
                    val dr = abs(x0 - right)
                    val edge = when {
                        canTrim && dl <= slop && dl <= dr -> DragKind.CropStart
                        canTrim && dr <= slop -> DragKind.CropEnd
                        else -> null
                    }
                    fun commit(a: ActiveDrag) {
                        val fin = previewTrack(a, c.hScroll.value.toFloat(), c.ppsPx, c::snapSec, c.cropMode)
                        setDragRef(null)
                        if (!a.moved) return
                        if (a.kind == DragKind.Lift) {
                            if (fin.offsetMs != a.base.offsetMs) act.onMoveClip(tr.id, fin.offsetMs)
                        } else {
                            if (fin.trimStartMs != a.base.trimStartMs || fin.trimEndMs != a.base.trimEndMs) {
                                act.onCropClip(tr.id, fin.trimStartMs, fin.trimEndMs, fin.offsetMs)
                            }
                        }
                    }
                    if (edge != null) {
                        down.consume()
                        act.onDismissMenu()
                        act.onSelect(tr.id)
                        val a = ActiveDrag(edge, tr, x0)
                        a.viewX = x0 - c.hScroll.value
                        setDragRef(a)
                        drag(down.id) { ch ->
                            ch.consume()
                            a.viewX = ch.position.x - c.hScroll.value
                            if (abs(ch.position.x - x0) > 1f) a.moved = true
                        }
                        commit(a)
                        return@awaitEachGesture
                    }
                    if (clip && x0 >= left && x0 <= right) {
                        val lp = awaitLongPressOrCancellation(down.id)
                        if (lp != null) {
                            if (c.live) {
                                act.onNotify("Pause to edit clips")
                                waitForUpOrCancellation()
                                return@awaitEachGesture
                            }
                            act.onHaptic()
                            act.onDismissMenu()
                            act.onSelect(tr.id)
                            val a = ActiveDrag(DragKind.Lift, tr, x0)
                            a.viewX = x0 - c.hScroll.value
                            setDragRef(a)
                            drag(down.id) { ch ->
                                ch.consume()
                                a.viewX = ch.position.x - c.hScroll.value
                                if (abs(ch.position.x - x0) > 2f) a.moved = true
                            }
                            commit(a)
                        } else {
                            val up = currentEvent.changes.firstOrNull { it.id == down.id }
                            val isTap = up != null && !up.pressed && !up.isConsumed
                            if (isTap) {
                                if (c.live) act.onNotify("Pause to edit clips")
                                else {
                                    val g = coords
                                    val origin = g?.localToWindow(Offset(left, 0f)) ?: Offset.Zero
                                    act.onClipTap(tr, Rect(origin.x, origin.y, origin.x + (right - left), origin.y + size.height))
                                }
                            }
                        }
                        return@awaitEachGesture
                    }
                    // Empty lane: tap moves the playhead there and selects the track; dragging scrolls the timeline.
                    val up = waitForUpOrCancellation()
                    if (up != null && !c.live) {
                        act.onSelect(tr.id)
                        act.onDismissMenu()
                        act.onSeek(c.snapSec(up.position.x / c.ppsPx).coerceAtLeast(0f))
                    }
                }
            }
    ) {
        if (hasClip) {
            val fromMs = eff.trimStartMs
            val toMs = (eff.durationSec * 1000f).toInt() - eff.trimEndMs
            val clipLeftPx = eff.offsetMs / 1000f * m.ppsPx
            val scrollNow = { m.hScroll.value.toFloat() }

            // Crop mode shows the audio that was cut off, dimmed, so it can be dragged back in.
            if (m.cropMode) {
                if (eff.trimStartMs > 0) {
                    val w = (eff.trimStartMs / 1000f * m.dpPerSec).dp
                    ClipWave(
                        peaks, 0, eff.trimStartMs, color.copy(alpha = .28f),
                        Modifier.offset(x = clipLeftDp - w).width(w).fillMaxHeight().padding(vertical = 12.dp),
                        scrollNow, clipLeftPx - eff.trimStartMs / 1000f * m.ppsPx, m.viewportPx,
                    )
                }
                if (eff.trimEndMs > 0) {
                    val w = (eff.trimEndMs / 1000f * m.dpPerSec).dp
                    ClipWave(
                        peaks, toMs, (eff.durationSec * 1000f).toInt(), color.copy(alpha = .28f),
                        Modifier.offset(x = clipLeftDp + clipWidthDp).width(w).fillMaxHeight().padding(vertical = 12.dp),
                        scrollNow, clipLeftPx + windowMs(eff) / 1000f * m.ppsPx, m.viewportPx,
                    )
                }
            }
            if (lifted) {
                // Ghost where the clip came from.
                val gl = (d!!.base.offsetMs / 1000f * m.dpPerSec).dp
                Box(
                    Modifier.offset(x = gl).width(clipWidthDp).fillMaxHeight().padding(vertical = 8.dp)
                        .border(1.dp, Color.White.copy(alpha = .25f), RoundedCornerShape(3.dp))
                )
            }
            val shape = if (selected || lifted) RoundedCornerShape(7.dp) else RoundedCornerShape(3.dp)
            Box(
                Modifier.offset(x = clipLeftDp).width(clipWidthDp).fillMaxHeight()
                    .padding(vertical = if (selected || lifted) 5.dp else 9.dp)
                    .border(if (selected || lifted) 2.dp else 1.dp, if (selected || lifted) Color.White else color.copy(alpha = .45f), shape)
                    .clip(shape)
                    .background(color.copy(alpha = if (lifted) .26f else .12f))
            ) {
                ClipWave(
                    peaks, fromMs, toMs, color.copy(alpha = if (t.muted) .45f else 1f), Modifier.fillMaxSize().padding(vertical = 3.dp),
                    scrollNow, clipLeftPx, m.viewportPx,
                )
                FadeCurves(eff)
                if (selected) Box(
                    Modifier.align(Alignment.Center).fillMaxWidth()
                        .drawBehind {
                            drawLine(
                                Color(0xE6D47CDE), Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 4f)),
                            )
                        }
                )
            }
            if (showHandles) {
                val handleLeftDp = max(clipLeftDp.value, HandleInset.value).dp
                Handle(Modifier.align(Alignment.CenterStart).offset(x = handleLeftDp - 7.dp))
                Handle(Modifier.align(Alignment.CenterStart).offset(x = clipLeftDp + clipWidthDp - 5.dp))
                if (d != null && d.kind != DragKind.Lift) {
                    val sec = if (d.kind == DragKind.CropStart) eff.offsetMs / 1000f else (eff.offsetMs + windowMs(eff)) / 1000f
                    val at = if (d.kind == DragKind.CropStart) handleLeftDp else clipLeftDp + clipWidthDp
                    Text(
                        "%d:%04.1f".format((sec / 60).toInt(), sec % 60), color = Color.White, fontSize = 10.sp,
                        modifier = Modifier.align(Alignment.TopStart).offset(x = at - 16.dp, y = 0.dp)
                            .background(Color(0xCC000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Handle(modifier: Modifier) {
    Box(modifier.size(12.dp, 24.dp).clip(RoundedCornerShape(99.dp)).background(Color.White))
}

/** Fade shapes drawn on the clip: they follow the In/Out sliders live. */
@Composable
private fun FadeCurves(t: Track) {
    val ms = max(1, windowMs(t)).toFloat()
    val fi = t.fadeInMs.coerceIn(0, ms.toInt()).toFloat()
    val fo = t.fadeOutMs.coerceIn(0, (ms - fi).toInt().coerceAtLeast(0)).toFloat()
    if (fi <= 0f && fo <= 0f) return
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val shade = Color(0x66000000)
        val line = Color(0xCCFFFFFF)
        if (fi > 0f) {
            val l = fi / ms * w
            val p = androidx.compose.ui.graphics.Path().apply { moveTo(0f, 0f); lineTo(l, 0f); lineTo(0f, h); close() }
            drawPath(p, shade)
            drawLine(line, Offset(0f, h), Offset(l, 0f), strokeWidth = 1.5.dp.toPx())
        }
        if (fo > 0f) {
            val r = w - fo / ms * w
            val p = androidx.compose.ui.graphics.Path().apply { moveTo(w, 0f); lineTo(r, 0f); lineTo(w, h); close() }
            drawPath(p, shade)
            drawLine(line, Offset(r, 0f), Offset(w, h), strokeWidth = 1.5.dp.toPx())
        }
    }
}
