package com.dfox.onion.ui.studio

import com.dfox.onion.data.Track
import com.dfox.onion.data.TrackKind
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipHandleTest {
    private val pps = 100f   // 100 px per second, no scroll
    private fun clip(offsetMs: Int = 0, trimStart: Int = 0, trimEnd: Int = 0) =
        Track(id = "c", name = "c", kind = TrackKind.Vocal, audioFile = "c.wav", durationSec = 10f, offsetMs = offsetMs, trimStartMs = trimStart, trimEndMs = trimEnd)
    /** Drag a handle by [seconds] (positive = right) and return the clip as it would look. */
    private fun drag(kind: DragKind, base: Track, seconds: Float): Track {
        val d = ActiveDrag(kind, base, downContentX = 500f)
        d.viewX = 500f + seconds * pps
        return previewTrack(d, 0f, pps, { it })
    }

    @Test fun endHandleTrimsThenDraggingBackRestoresTheFullLength() {
        val trimmed = drag(DragKind.CropEnd, clip(), -2f)
        assertEquals(2000, trimmed.trimEndMs)
        val restored = drag(DragKind.CropEnd, trimmed, +2f)
        assertEquals(0, restored.trimEndMs)
    }

    @Test fun endHandleStopsAtTheOriginalLengthWhenDraggedFurtherOut() {
        val restored = drag(DragKind.CropEnd, clip(trimEnd = 2000), +6f)
        assertEquals(0, restored.trimEndMs)    // never longer than the recording
    }

    @Test fun startHandleTrimsAndRestoresWithTheAudioStayingPut() {
        val trimmed = drag(DragKind.CropStart, clip(offsetMs = 1000), +3f)
        assertEquals(3000, trimmed.trimStartMs); assertEquals(4000, trimmed.offsetMs)    // audio that was at 1 s+3 s is still at 4 s
        val restored = drag(DragKind.CropStart, trimmed, -3f)
        assertEquals(0, restored.trimStartMs); assertEquals(1000, restored.offsetMs)     // back to the initial start and length
    }

    @Test fun startHandleStopsAtTheOriginalStartWhenDraggedFurtherOut() {
        val restored = drag(DragKind.CropStart, clip(offsetMs = 3000, trimStart = 3000), -9f)
        assertEquals(0, restored.trimStartMs); assertEquals(0, restored.offsetMs)
    }

    @Test fun aClipCannotBeTrimmedAwayCompletely() {
        val t = drag(DragKind.CropEnd, clip(), -20f)
        assertEquals(10_000 - 50, t.trimEndMs)    // at least 50 ms stays
    }
}
