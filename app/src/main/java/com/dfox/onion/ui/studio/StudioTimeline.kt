package com.dfox.onion.ui.studio

import kotlinx.coroutines.Job
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.foundation.gestures.ScrollableDefaults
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dfox.onion.audio.EngineState
import androidx.compose.foundation.layout.BoxScope
import com.dfox.onion.data.Track
import com.dfox.onion.data.lane
import com.dfox.onion.data.TrackKind
import com.dfox.onion.ui.theme.OnionColors as C
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

val StudioPurple = Color(0xFFD27FDD)
private val PlayheadWhite = Color.White

/** The engine's latest reported position and the time it was seen, for the per-frame smoothing of the playhead. */
private class PosClock { var pos = 0f; var at = 0L }

/**
 * The smoothed playhead time shown in the top readout, so the clock and the playhead read one value.
 * Written at most once per 0.1 s step, so the screen only recomposes as often as the readout changes.
 */
class ReadoutClock { var sec by mutableFloatStateOf(0f) }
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

/**
 * The clip as it would look if the finger lifted now. Crop moves the start together with the trim, so audio stays in place.
 * A handle can be dragged back out as well as in: it stops exactly at the clip's full original length (nothing trimmed), so a trim is
 * undone by dragging the knob back past the end of the audio, as well as by Undo.
 */
fun previewTrack(d: ActiveDrag, scrollPx: Float, ppsPx: Float, snapSec: (Float) -> Float, canRestore: Boolean = true): Track {
    val b = d.base
    val dxMs = (((d.viewX + scrollPx) - d.downContentX) / ppsPx * 1000f).toInt()
    val maxMs = (b.durationSec * 1000f).toInt()
    return when (d.kind) {
        DragKind.Lift -> {
            val off = (snapSec((b.offsetMs + dxMs) / 1000f) * 1000f).roundToInt()
            b.copy(offsetMs = off.coerceIn(0, 600_000))   // stops at the track label edge (time 0); the clip is never trimmed or hidden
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
    /** Long press on an empty part of a lane: track id, time in seconds at the press, and the press point on screen. */
    val onEmptyLongPress: (String, Float, Rect) -> Unit = { _, _, _ -> },
    /** A long press on a clip that doesn't move: toggles it as one of the two clips to merge. */
    val onClipMark: (Track) -> Unit = {},
    /** Crop mode: a crop line was grabbed, and then dragged to [Float] seconds. */
    val onCropBegin: () -> Unit = {},
    val onCropDrag: (CropEdge, Float) -> Unit = { _, _ -> },
)

private val MergeMark = Color(0xFFFFC857)

/** One of the two project crop lines. */
enum class CropEdge { Start, End }

/** Where the crop lines sit (seconds) and whether each one has been moved away from the content edge. */
class CropView(val startSec: Float, val endSec: Float, val startSet: Boolean, val endSet: Boolean)

/** First clip start and last clip end, in ms. The default crop lines sit here. */
fun timelineSpanMs(tracks: List<Track>): Pair<Int, Int> {
    val clips = tracks.filter { it.audioFile != null }
    if (clips.isEmpty()) return 0 to 0
    return clips.minOf { it.offsetMs }.coerceAtLeast(0) to clips.maxOf { it.offsetMs + windowMs(it) }
}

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
    val marks: Set<String> = emptySet(),
    val crop: CropView = CropView(0f, 0f, false, false),
    val grab: BooleanArray = BooleanArray(1),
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
    mergeMarks: Set<String> = emptySet(),
    cropStartMs: Int? = null,
    cropEndMs: Int? = null,
    readout: ReadoutClock = remember { ReadoutClock() },
) {
    val density = LocalDensity.current
    val span = remember(tracks) { timelineSpanMs(tracks) }
    val cropView = CropView(
        startSec = (cropStartMs ?: span.first) / 1000f,
        endSec = (cropEndMs ?: span.second) / 1000f,
        startSet = cropStartMs != null,
        endSet = cropEndMs != null,
    )
    val ppsPx = with(density) { dpPerSec.dp.toPx() }
    val infoPx = with(density) { InfoW.toPx() }
    val live = eng.playing || eng.recording
    val ordered = remember(tracks) { tracks.filter { it.kind != TrackKind.Beat } + tracks.filter { it.kind == TrackKind.Beat } }
    val maxEnd = ordered.maxOfOrNull { (it.offsetMs + windowMs(it)) / 1000f } ?: 0f
    val lenSec = max(10f, ceil(max(maxEnd, if (live) eng.positionSec else 0f) / 5f) * 5f)
    val widthDp = max(560f, (lenSec + 20f) * dpPerSec)
    var drag by remember { mutableStateOf<ActiveDrag?>(null) }
    var headOverride by remember { mutableStateOf<Float?>(null) }
    var headDragging by remember { mutableStateOf(false) }   // the knob is being dragged
    var headViewX by remember { mutableFloatStateOf(0f) }    // the knob's x inside the track area (0 = the track-label edge, vwPx = the phone's right edge)
    var anchorPx by remember { mutableFloatStateOf(0f) }
    var smoothSec by remember { mutableFloatStateOf(eng.positionSec) }   // per-frame position while playing or recording
    val scope = rememberCoroutineScope()
    val fling = ScrollableDefaults.flingBehavior()
    var flingJob by remember { mutableStateOf<Job?>(null) }
    val grab = remember { BooleanArray(1) }   // a lane is dragging a crop line, so don't pan
    val zoomNow by rememberUpdatedState(dpPerSec)
    val onZoomNow by rememberUpdatedState(onZoom)

    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black)) {
        val vwPx = (constraints.maxWidth - infoPx).coerceAtLeast(60f)
        val m = Metrics(ppsPx, dpPerSec, live, cropMode, snapOn, gridOn, bpm, selectedId, armedId, hScroll, vwPx, mergeMarks, cropView, grab)

        // While playing or recording the tracks scroll under the playhead so it stays where it was; stopped, it just marks the spot.
        LaunchedEffect(live) { if (live) anchorPx = (eng.positionSec * ppsPx - hScroll.value).coerceIn(0f, vwPx) }
        // Smooth playhead. The engine reports its position about 30 times a second with timer jitter, and the screen redraws at 60 Hz or more,
        // so drawing the reported value directly steps and stutters. Instead the position is advanced by real time on every frame and nudged
        // toward the engine's clock (snapping on a seek or loop). The scroll and the playhead both follow this one value in the same frame, so
        // they can no longer disagree by a frame, which was the visible jitter.
        val clock = remember { PosClock() }
        LaunchedEffect(eng.positionSec) { clock.pos = eng.positionSec; clock.at = System.nanoTime() }
        val enginePos by rememberUpdatedState(eng.positionSec)
        LaunchedEffect(live, ppsPx, vwPx) {
            if (!live) return@LaunchedEffect
            smoothSec = enginePos
            readout.sec = enginePos
            var last = 0L
            while (true) {
                val now = withFrameNanos { it }
                val dt = if (last == 0L) 0f else (now - last) / 1_000_000_000f
                last = now
                val target = clock.pos + (now - clock.at) / 1_000_000_000f   // where the engine's clock says we are right now
                val err = target - smoothSec
                // Time-based ease: the same glide at 60, 90 or 120 Hz. A seek or loop (more than 0.6 s off) still jumps.
                smoothSec = max(0f, if (abs(err) > 0.6f) target else smoothSec + err * (1f - exp(-dt / 0.06f)))
                // Only the readout's 0.1 s step is pushed to Compose; the playhead itself is drawn each frame.
                if (kotlin.math.floor(smoothSec * 10f) != kotlin.math.floor(readout.sec * 10f)) readout.sec = smoothSec
                val a = anchorPx.coerceIn(min(vwPx * .35f, with(density) { 140.dp.toPx() }), vwPx * .6f)
                // Round once, and draw the playhead from this same applied scroll, so the track and the head never disagree by a pixel.
                hScroll.scrollTo(max(0f, smoothSec * ppsPx - a).roundToInt())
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

        // Dragging the playhead to the track-label edge or to the phone's right edge keeps scrolling the timeline while the finger stays there,
        // faster the deeper into the edge zone, and the playhead keeps following the finger: it seeks as the content moves under it.
        val mNow by rememberUpdatedState(m)
        LaunchedEffect(headDragging) {
            if (!headDragging) return@LaunchedEffect
            val zone = with(density) { 56.dp.toPx() }
            while (true) {
                val x = headViewX
                val v = when {
                    x < zone -> -min(1f, (zone - x) / zone) * 20f
                    x > vwPx - zone -> min(1f, (x - (vwPx - zone)) / zone) * 20f
                    else -> 0f
                }
                if (v != 0f) {
                    val before = hScroll.value
                    hScroll.scrollBy(v)
                    if (hScroll.value != before) {
                        val sec = mNow.snapSec((x + hScroll.value) / mNow.ppsPx).coerceAtLeast(0f)
                        headOverride = sec
                        actions.onSeek(sec)
                    }
                }
                delay(16)
            }
        }

        Column(
            Modifier.fillMaxSize()
            // One handler pans the whole timeline, from the ruler, lanes, labels and empty space. It looks first (Initial pass), so a
            // touch during a fling only stops it, and lifted clips, trim handles and crop lines are left to the lane that holds them.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    grab[0] = false
                    val caught = flingJob?.isActive == true
                    flingJob?.cancel()
                    if (caught) down.consume()
                    val tracker = VelocityTracker()
                    var total = Offset.Zero
                    var panning = false
                    tracker.addPosition(down.uptimeMillis, total)
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (ev.changes.count { it.pressed } >= 2 || drag != null || grab[0]) break
                        val d = ch.positionChange()
                        total += d
                        tracker.addPosition(ch.uptimeMillis, total)
                        if (ch.changedToUp() || !ch.pressed) {
                            if (panning || caught) ch.consume()
                            if (panning && !mNow.live) {
                                val vx = tracker.calculateVelocity().x
                                flingJob = scope.launch { hScroll.scroll { with(fling) { performFling(-vx) } } }
                            }
                            break
                        }
                        if (!panning) {
                            val slop = viewConfiguration.touchSlop
                            if (abs(total.x) > slop && abs(total.x) > abs(total.y)) {
                                panning = true
                                hScroll.dispatchRawDelta(-total.x)
                            } else if (abs(total.y) > slop) break   // vertical: the track list takes it
                        } else hScroll.dispatchRawDelta(-d.x)
                        if (panning || caught) ch.consume()
                    }
                }
            }
            .pointerInput(Unit) {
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
                // One row per lane. A split puts both halves in the same lane, so they share a row.
                val lanes = remember(ordered) { ordered.groupBy { it.lane }.values.toList() }
                val liveAt = lanes.indexOfLast { it.first().kind != TrackKind.Beat } + 1
                lanes.forEachIndexed { i, parts ->
                    if (i == liveAt && eng.recording) LiveRow(m, widthDp, livePeaks, recordFrom) { if (live) smoothSec else eng.positionSec }
                    TrackRow(
                        parts = parts, m = m, widthDp = widthDp,
                        active = drag, setDrag = { drag = it }, actions = actions,
                    )
                }
                if (liveAt >= lanes.size && eng.recording) LiveRow(m, widthDp, livePeaks, recordFrom) { if (live) smoothSec else eng.positionSec }
                Spacer(Modifier.height(24.dp))
            }
        }

        // Playhead: a white line with a knob. Only the knob takes touches, so clips under the line stay tappable.
        val knobW = 40.dp
        Box(
            Modifier
                .offset {
                    // Read here, in the layout phase: the playhead moves every frame without recomposing the whole timeline.
                    val headSec = headOverride ?: if (live) smoothSec else eng.positionSec
                    IntOffset((infoPx + (headSec * ppsPx - hScroll.value).coerceIn(0f, vwPx) - knobW.toPx() / 2f).roundToInt(), 0)
                }
                .width(knobW).fillMaxHeight()
        ) {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 9.dp).width(2.dp).fillMaxHeight().background(PlayheadWhite))
            Box(
                Modifier.align(Alignment.TopCenter).size(knobW, 30.dp).pointerInput(live, ppsPx, vwPx, snapOn, bpm) {
                    if (live) return@pointerInput
                    detectDragGestures(
                        onDragStart = {
                            flingJob?.cancel()
                            headViewX = (eng.positionSec * ppsPx - hScroll.value).coerceIn(0f, vwPx)
                            headOverride = eng.positionSec
                            headDragging = true
                        },
                        onDragEnd = { headOverride = null; headDragging = false },
                        onDragCancel = { headOverride = null; headDragging = false },
                        onDrag = { change, amount ->
                            change.consume()
                            headViewX = (headViewX + amount.x).coerceIn(0f, vwPx)   // the edge loop above does the scrolling, also while the finger is still
                            val sec = m.snapSec(((headViewX + hScroll.value) / ppsPx)).coerceAtLeast(0f)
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

        // Crop mode: ONE line at the start and ONE at the end of the project's content, each running from the ruler down through every track.
        // Dragging either moves it for all tracks at once (the project's crop bounds); no track is cropped on its own.
        val cropNow by rememberUpdatedState(cropView)
        if (cropMode) {
            val edges = listOf(CropEdge.Start to cropView.startSec, CropEdge.End to cropView.endSec)
            edges.forEach { (edge, sec) ->
                val x = infoPx + sec * ppsPx - hScroll.value
                if (x >= infoPx - 1f && x <= infoPx + vwPx + 1f) {
                    var viewX by remember(edge) { mutableFloatStateOf(0f) }
                    Box(
                        Modifier
                            .offset { IntOffset((x - knobW.toPx() / 2f).roundToInt(), 0) }
                            .width(knobW).fillMaxHeight()
                            .pointerInput(edge, ppsPx, vwPx, snapOn, bpm) {
                                detectDragGestures(
                                    onDragStart = { flingJob?.cancel(); actions.onCropBegin(); viewX = (if (edge == CropEdge.Start) cropNow.startSec else cropNow.endSec) * ppsPx - hScroll.value },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        viewX = (viewX + amount.x).coerceIn(0f, vwPx)
                                        actions.onCropDrag(edge, mNow.snapSec((viewX + hScroll.value) / ppsPx).coerceAtLeast(0f))
                                    },
                                )
                            },
                    ) {
                        Box(Modifier.align(Alignment.TopCenter).width(2.dp).fillMaxHeight().background(CropLine))
                        Box(
                            Modifier.align(Alignment.TopCenter).padding(top = 34.dp).size(26.dp, 40.dp).clip(RoundedCornerShape(10.dp)).background(CropLine),
                            contentAlignment = Alignment.Center,
                        ) { Text(if (edge == CropEdge.Start) "›" else "‹", color = Color.Black, fontSize = 24.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }
    }
}

private val CropLine = Color(0xFFFFC857)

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
private fun LiveRow(m: Metrics, widthDp: Float, peaks: LivePeaks, recordFrom: Float, nowSec: () -> Float) {
    val bring = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    LaunchedEffect(Unit) { bring.bringIntoView() }          // recording started: make sure the row being recorded is on screen
    Row(Modifier.fillMaxWidth().height(RowH).bringIntoViewRequester(bring)) {
        Row(Modifier.width(InfoW).fillMaxHeight().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Mic, null, tint = C.Danger, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Recording", color = C.Danger, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
        // The whole lane goes dark red while recording; the take is a lighter rounded clip that starts at the playhead the moment
        // recording starts (before any sound arrives) and grows with the clock. A dotted line marks silence, bars appear as vocals come in.
        Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF2E0200)).horizontalScroll(m.hScroll, enabled = false)) {
            Canvas(Modifier.width(widthDp.dp).fillMaxHeight()) {
                val h = size.height
                val mid = h / 2f
                val x0 = recordFrom * m.ppsPx
                peaks.version                                  // subscribe this draw to new samples
                val secPerPeak = peaks.secPerPeak
                val xPk = x0 + peaks.size * secPerPeak * m.ppsPx
                val x1 = max(xPk, nowSec() * m.ppsPx)          // follows the clock, so the clip shows from the first frame
                val vis0 = m.hScroll.value.toFloat()
                val vis1 = vis0 + m.viewportPx
                val pad = 8.dp.toPx()
                if (x1 > x0 && x1 > vis0 - pad && x0 < vis1 + pad) {
                    drawRoundRect(
                        Color(0xFF5A0500), Offset(x0, pad), Size(x1 - x0, h - 2 * pad),
                        androidx.compose.ui.geometry.CornerRadius(10.dp.toPx()),
                    )
                }
                val dot = 2.dp.toPx()
                var d = max(x0 + 3.dp.toPx(), vis0 - dot)
                d -= (d - x0) % (dot * 2.5f)
                val dEnd = min(x1 - 3.dp.toPx(), vis1 + dot)
                while (d < dEnd) {
                    if (d >= x0 + 3.dp.toPx()) drawRect(Color(0xFFFF2A10), Offset(d, mid - dot / 2f), Size(dot, dot))
                    d += dot * 2.5f
                }
                val step = max(2.dp.toPx(), 2f)
                var x = max(x0, vis0 - step)
                while (peaks.size > 0 && x < xPk && x < vis1 + step) {
                    val i = (((x - x0) / m.ppsPx) / secPerPeak).toInt().coerceIn(0, peaks.size - 1)
                    val j = (((x - x0 + step) / m.ppsPx) / secPerPeak).toInt().coerceIn(i, peaks.size - 1)
                    var pk = 0f
                    for (k in i..j) if (peaks[k] > pk) pk = peaks[k]
                    // pk is already on the meter's dB scale. Squaring keeps room noise small and lets the voice rise and fall; a gain here
                    // flattened everything above a whisper to full height.
                    val bh = (min(1f, pk * pk * 1.3f) * (h - 22.dp.toPx())).coerceAtLeast(dot)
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
    parts: List<Track>, m: Metrics, widthDp: Float,
    active: ActiveDrag?, setDrag: (ActiveDrag?) -> Unit, actions: TimelineActions,
) {
    val t = parts.first()                                   // the lane's name, buttons and settings come from its first clip
    val selected = parts.any { m.selectedId == it.id }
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
        Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(m.hScroll, enabled = false)) {
            Lane(parts, m, widthDp, active, setDrag, actions, color)
        }
    }
}

@Composable
private fun Lane(
    parts: List<Track>, m: Metrics, widthDp: Float,
    active: ActiveDrag?, setDrag: (ActiveDrag?) -> Unit, actions: TimelineActions, color: Color,
) {
    val partsRef by rememberUpdatedState(parts)
    val mRef by rememberUpdatedState(m)
    val actionsRef by rememberUpdatedState(actions)
    val setDragRef by rememberUpdatedState(setDrag)
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }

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
            .drawBehind {
                // Cropped areas are dimmed on every track.
                val cv = m.crop
                val dim = Color.Black.copy(alpha = .6f)
                if (cv.startSet) drawRect(dim, Offset(0f, 0f), Size((cv.startSec * m.ppsPx).coerceAtLeast(0f), size.height))
                if (cv.endSet) {
                    val x = cv.endSec * m.ppsPx
                    drawRect(dim, Offset(x, 0f), Size((size.width - x).coerceAtLeast(0f), size.height))
                }
                // The two crop lines themselves are drawn once over the whole timeline (see CropLines), not per track.
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val c = mRef
                    val ps = partsRef
                    val act = actionsRef
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val x0 = down.position.x
                    val slop = 26.dp.toPx()
                    // Crop mode: a press near one of the two lines drags that line across all tracks.
                    if (c.cropMode) {
                        val near = 24.dp.toPx()
                        val ds = abs(x0 - c.crop.startSec * c.ppsPx)
                        val de = abs(x0 - c.crop.endSec * c.ppsPx)
                        if (minOf(ds, de) <= near) {
                            val edge = if (ds <= de) CropEdge.Start else CropEdge.End
                            down.consume()
                            c.grab[0] = true
                            act.onCropBegin()
                            drag(down.id) { ch ->
                                ch.consume()
                                act.onCropDrag(edge, c.snapSec(ch.position.x / c.ppsPx).coerceAtLeast(0f))
                            }
                            return@awaitEachGesture
                        }
                    }
                    // The clip under the finger (inside first, then within the handle slop). An empty spot uses the lane's first clip.
                    fun spanOf(p: Track): Pair<Float, Float> {
                        val l = p.offsetMs / 1000f * c.ppsPx
                        return l to l + windowMs(p) / 1000f * c.ppsPx
                    }
                    // Split pieces sit edge to edge, so one touch can be on two clips' edges. The selected clip's knob wins: it is the one showing them.
                    val handleSlop = min(slop, 20.dp.toPx())
                    val selHit = ps.firstOrNull { p ->
                        if (p.id != c.selectedId || p.audioFile == null || c.live || c.cropMode) return@firstOrNull false
                        val (l, r) = spanOf(p)
                        r > l && (abs(x0 - max(l, HandleInset.toPx())) <= handleSlop || abs(x0 - r) <= handleSlop)
                    }
                    val hit = selHit
                        ?: ps.firstOrNull { p -> val (l, r) = spanOf(p); x0 >= l && x0 <= r }
                        ?: ps.firstOrNull { p -> val (l, r) = spanOf(p); x0 >= l - slop && x0 <= r + slop }
                    val tr = hit ?: ps.first()
                    val left = tr.offsetMs / 1000f * c.ppsPx
                    val handleLeft = max(left, HandleInset.toPx())      // a clip starting before 0 keeps a reachable start handle on screen
                    val right = left + windowMs(tr) / 1000f * c.ppsPx
                    val clip = hit != null && tr.audioFile != null && right > left
                    val canTrim = clip && !c.live && !c.cropMode && c.selectedId == tr.id
                    val dl = abs(x0 - handleLeft)
                    val dr = abs(x0 - right)
                    val edge = when {
                        canTrim && dl <= slop && dl <= dr -> DragKind.CropStart
                        canTrim && dr <= slop -> DragKind.CropEnd
                        else -> null
                    }
                    fun commit(a: ActiveDrag) {
                        val fin = previewTrack(a, c.hScroll.value.toFloat(), c.ppsPx, c::snapSec)
                        setDragRef(null)
                        if (!a.moved) {
                        if (a.kind == DragKind.Lift) act.onClipMark(tr)     // long press without moving: mark for merge
                        return
                    }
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
                        } else if (currentEvent.changes.any { it.id == down.id && it.pressed }) {
                            return@awaitEachGesture   // the timeline took the drag
                        } else {
                            val up = currentEvent.changes.firstOrNull { it.id == down.id }
                            val isTap = up != null && !up.pressed && !up.isConsumed
                            if (isTap) {
                                if (c.live) act.onNotify("Pause to edit clips")
                                else {
                                    val g = coords
                                    val origin = g?.localToWindow(Offset(left, 0f)) ?: Offset.Zero
                                    act.onSeek(c.snapSec(up!!.position.x / c.ppsPx).coerceAtLeast(0f))
                                    act.onClipTap(tr, Rect(origin.x, origin.y, origin.x + (right - left), origin.y + size.height))
                                }
                            }
                        }
                        return@awaitEachGesture
                    }
                    // Empty lane: a long press offers "Paste here" at the pressed spot; a tap moves the playhead
                    // there and selects the track; dragging scrolls the timeline.
                    val lp = awaitLongPressOrCancellation(down.id)
                    if (lp != null) {
                        if (!c.live) {
                            act.onHaptic()
                            act.onSelect(tr.id)
                            act.onDismissMenu()
                            val origin = coords?.localToWindow(Offset(x0, 0f)) ?: Offset.Zero
                            act.onEmptyLongPress(tr.id, c.snapSec(x0 / c.ppsPx).coerceAtLeast(0f),
                                Rect(origin.x, origin.y, origin.x + 2f, origin.y + size.height))
                        }
                        waitForUpOrCancellation()
                        return@awaitEachGesture
                    }
                    if (currentEvent.changes.any { it.id == down.id && it.pressed }) {
                        return@awaitEachGesture   // the timeline took the drag
                    }
                    val up = currentEvent.changes.firstOrNull { it.id == down.id }
                    val tapped = up != null && !up.pressed && !up.isConsumed && abs(up.position.x - x0) < 8.dp.toPx()
                    if (up != null && tapped && !c.live) {
                        act.onSelect(tr.id)
                        act.onDismissMenu()
                        act.onSeek(c.snapSec(up.position.x / c.ppsPx).coerceAtLeast(0f))
                    }
                }
            }
    ) {
        parts.forEach { p ->
            key(p.id) {
                val dd = active?.takeIf { it.trackId == p.id }
                val eff = if (dd != null) previewTrack(dd, m.hScroll.value.toFloat(), m.ppsPx, m::snapSec) else p
                LanePiece(p, eff, dd, m.selectedId == p.id, color, m)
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


@Composable
private fun BoxScope.LanePiece(p: Track, eff: Track, dd: ActiveDrag?, selected: Boolean, color: Color, m: Metrics) {
    val peaks = rememberPeaks(p.audioFile)
    val d = dd
    val hasClip = eff.audioFile != null && windowMs(eff) > 0
    val clipLeftDp = (eff.offsetMs / 1000f * m.dpPerSec).dp
    val clipWidthDp = max(2f, windowMs(eff) / 1000f * m.dpPerSec).dp
    val lifted = d?.kind == DragKind.Lift
    val showHandles = hasClip && !m.live && selected && !m.cropMode
    val marked = m.marks.contains(p.id)
        if (hasClip) {
            val fromMs = eff.trimStartMs
            val toMs = (eff.durationSec * 1000f).toInt() - eff.trimEndMs
            val clipLeftPx = eff.offsetMs / 1000f * m.ppsPx
            val scrollNow = { m.hScroll.value.toFloat() }

            if (lifted) {
                // Ghost where the clip came from.
                val gl = ((d?.base?.offsetMs ?: eff.offsetMs) / 1000f * m.dpPerSec).dp
                Box(
                    Modifier.offset(x = gl).width(clipWidthDp).fillMaxHeight().padding(vertical = 8.dp)
                        .border(1.dp, Color.White.copy(alpha = .25f), RoundedCornerShape(3.dp))
                )
            }
            val shape = if (selected || lifted) RoundedCornerShape(7.dp) else RoundedCornerShape(3.dp)
            Box(
                Modifier.offset(x = clipLeftDp).width(clipWidthDp).fillMaxHeight()
                    .padding(vertical = if (selected || lifted) 5.dp else 9.dp)
                    .border(
                        if (marked || selected || lifted) 2.dp else 1.dp,
                        if (marked) MergeMark else if (selected || lifted) Color.White else color.copy(alpha = .45f), shape,
                    )
                    .clip(shape)
                    .background(color.copy(alpha = if (lifted) .26f else .12f))
            ) {
                ClipWave(
                    peaks, fromMs, toMs, color.copy(alpha = if (p.muted) .45f else 1f), Modifier.fillMaxSize().padding(vertical = 3.dp),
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
