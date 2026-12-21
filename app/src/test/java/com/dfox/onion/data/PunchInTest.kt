package com.dfox.onion.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PunchInTest {
    private var n = 0
    private fun clip(id: String, offsetMs: Int, durSec: Float, lane: String? = "L", trimStart: Int = 0, trimEnd: Int = 0, file: String? = "$id.wav") =
        Track(id = id, name = id, kind = TrackKind.Vocal, audioFile = file, durationSec = durSec, offsetMs = offsetMs, laneId = lane, trimStartMs = trimStart, trimEndMs = trimEnd)
    private fun fresh(id: String, startMs: Int, durSec: Float) = clip(id, startMs, durSec)
    private fun run(tracks: List<Track>, new: Track) = PunchIn.overwrite(tracks, "L", new) { "n${++n}" }
    private fun Track.span() = offsetMs to offsetMs + PunchIn.windowMs(this)

    @Test fun punchInTheMiddleSplitsTheOldClipAroundTheNewOne() {
        // old clip 0..10 s, new take 4..6 s
        val r = run(listOf(clip("a", 0, 10f)), fresh("new", 4000, 2f))
        assertEquals(setOf("a", "new", "n1"), r.map { it.id }.toSet())
        assertEquals(0 to 4000, r.first { it.id == "a" }.span())            // before the start spot: stays
        assertEquals(4000 to 6000, r.first { it.id == "new" }.span())       // the new take
        assertEquals(6000 to 10000, r.first { it.id == "n1" }.span())       // beyond where the playhead got to: its own clip
        assertEquals(6000, r.first { it.id == "n1" }.trimStartMs)           // and it plays the right part of the old audio
        assertTrue(r.all { it.lane == "L" })
    }

    @Test fun takeCoveringTheWholeClipReplacesIt() {
        val r = run(listOf(clip("a", 2000, 3f)), fresh("new", 0, 8f))
        assertEquals(listOf("new"), r.map { it.id })
    }

    @Test fun takeThatRunsPastTheEndOnlyTrimsTheTail() {
        val r = run(listOf(clip("a", 0, 10f)), fresh("new", 7000, 6f))
        assertEquals(0 to 7000, r.first { it.id == "a" }.span()); assertEquals(7000 to 13000, r.first { it.id == "new" }.span()); assertEquals(2, r.size)
    }

    @Test fun takeThatStartsBeforeAndEndsInsideKeepsTheTail() {
        val r = run(listOf(clip("a", 3000, 10f)), fresh("new", 0, 5f))
        assertEquals(setOf("new", "a"), r.map { it.id }.toSet())
        val a = r.first { it.id == "a" }
        assertEquals(5000 to 13000, a.span()); assertEquals(2000, a.trimStartMs)
    }

    @Test fun clipsAwayFromTheTakeAreUntouched() {
        val r = run(listOf(clip("a", 0, 2f), clip("b", 20000, 2f)), fresh("new", 5000, 3f))
        assertEquals(setOf("a", "b", "new"), r.map { it.id }.toSet())
        assertEquals(0 to 2000, r.first { it.id == "a" }.span()); assertEquals(20000 to 22000, r.first { it.id == "b" }.span())
    }

    @Test fun existingTrimsAreRespected() {
        // clip plays 1 s..9 s of its audio, placed at 0 → spans 0..8000. Punch 2..3 s.
        val r = run(listOf(clip("a", 0, 10f, trimStart = 1000, trimEnd = 1000)), fresh("new", 2000, 1f))
        val left = r.first { it.id == "a" }; val right = r.first { it.id == "n1" }
        assertEquals(0 to 2000, left.span()); assertEquals(1000, left.trimStartMs)
        assertEquals(3000 to 8000, right.span()); assertEquals(1000 + 3000, right.trimStartMs)
    }

    @Test fun otherLanesAreLeftAlone() {
        val other = clip("o", 0, 10f, lane = "M")
        val r = run(listOf(other, clip("a", 0, 10f)), fresh("new", 4000, 2f))
        assertEquals(other, r.first { it.id == "o" })
    }

    @Test fun tinyRemnantsAreDropped() {
        val r = run(listOf(clip("a", 0, 5f)), fresh("new", 10, 4.99f))   // 10 ms before, 0 ms after
        assertEquals(listOf("new"), r.map { it.id })
    }
}
