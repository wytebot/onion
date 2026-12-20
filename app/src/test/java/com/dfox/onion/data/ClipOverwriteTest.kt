package com.dfox.onion.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ClipOverwriteTest {
    private fun clip(id: String, off: Int, lenMs: Int) =
        Track(id = id, name = id, kind = TrackKind.Vocal, durationSec = lenMs / 1000f, audioFile = "$id.wav", offsetMs = off, laneId = "L")
    private var n = 0
    private fun carve(l: List<Track>, s: Int, e: Int) = ClipOverwrite.carve(l, "L", s, e) { "new${n++}" }
    private fun end(t: Track) = t.offsetMs + ClipOverwrite.visibleLenMs(t)

    @Test fun noOverlapLeavesClipsAlone() {
        val a = clip("a", 0, 1000)
        val (out, idx) = carve(listOf(a), 1000, 2000)
        assertEquals(listOf(a), out)
        assertEquals(1, idx)
    }

    @Test fun fullyCoveredClipIsRemoved() {
        val (out, idx) = carve(listOf(clip("a", 1000, 1000)), 500, 2500)
        assertEquals(emptyList<Track>(), out)
        assertEquals(0, idx)
    }

    @Test fun pasteOverTailTrimsEnd() {
        val (out, _) = carve(listOf(clip("a", 0, 2000)), 1500, 3000)
        assertEquals(1, out.size)
        assertEquals(500, out[0].trimEndMs)
        assertEquals(1500, end(out[0]))
    }

    @Test fun pasteOverHeadTrimsStartAndMovesIt() {
        val (out, _) = carve(listOf(clip("a", 1000, 2000)), 500, 1800)
        assertEquals(1, out.size)
        assertEquals(800, out[0].trimStartMs)
        assertEquals(1800, out[0].offsetMs)
        assertEquals(3000, end(out[0]))
    }

    @Test fun pasteInTheMiddleSplitsTheClip() {
        val (out, idx) = carve(listOf(clip("a", 0, 4000)), 1000, 2000)
        assertEquals(2, out.size)
        assertEquals(1000, end(out[0]))
        assertEquals(2000, out[1].offsetMs)
        assertEquals(2000, out[1].trimStartMs)
        assertEquals(4000, end(out[1]))
        assertEquals(2, idx)
    }

    @Test fun otherLanesAreUntouched() {
        val other = clip("b", 0, 4000).copy(laneId = "M")
        val (out, _) = carve(listOf(other, clip("a", 0, 4000)), 1000, 2000)
        assertEquals(other, out[0])
        assertEquals(3, out.size)
    }
}
