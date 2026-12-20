package com.dfox.onion.data

/**
 * Overwrite-paste: makes room in a lane for a clip that covers [startMs, endMs] on the timeline.
 * Every clip in [lane] that the range touches is cut back non-destructively (trim in/out), split in two
 * when the range falls in its middle, or dropped when the range covers it completely.
 * Clips in other lanes, and the order of the tracks, are left as they are.
 *
 * Returns the new track list and the index where the pasted clip belongs (right after the lane's last remaining clip).
 */
object ClipOverwrite {
    /** Pieces shorter than this are dropped rather than left as unplayable slivers. */
    const val MIN_PIECE_MS = 50

    fun visibleLenMs(t: Track): Int = ((t.durationSec * 1000).toInt() - t.trimStartMs - t.trimEndMs).coerceAtLeast(0)

    fun carve(tracks: List<Track>, lane: String, startMs: Int, endMs: Int, newId: () -> String = ::uid): Pair<List<Track>, Int> {
        val out = ArrayList<Track>(tracks.size + 1)
        var insertAt = -1
        for (c in tracks) {
            if (c.lane != lane) { out.add(c); continue }
            out.addAll(carveClip(c, lane, startMs, endMs, newId))
            insertAt = out.size
        }
        return out to (if (insertAt < 0) out.size else insertAt)
    }

    private fun carveClip(c: Track, lane: String, ps: Int, pe: Int, newId: () -> String): List<Track> {
        val cs = c.offsetMs
        val ce = cs + visibleLenMs(c)
        if (ce <= ps || cs >= pe) return listOf(c)            // no overlap
        val keepLeft = ps - cs                                  // audio kept before the paste
        val keepRight = ce - pe                                 // audio kept after the paste
        val pieces = ArrayList<Track>(2)
        if (keepLeft >= MIN_PIECE_MS) {
            val left = c.copy(laneId = lane, trimEndMs = c.trimEndMs + (ce - ps), fadeOutMs = 0)
            pieces.add(left.clampFades())
        }
        if (keepRight >= MIN_PIECE_MS) {
            val cut = pe - cs
            val reuse = pieces.isEmpty()                        // keep the original id when only the right part survives
            val right = c.copy(
                id = if (reuse) c.id else newId(),
                name = if (reuse) c.name else "${c.name} (part 2)",
                laneId = lane, offsetMs = pe, trimStartMs = c.trimStartMs + cut, fadeInMs = 0,
                createdAt = if (reuse) c.createdAt else System.currentTimeMillis(),
            )
            pieces.add(right.clampFades())
        }
        return pieces
    }

    private fun Track.clampFades(): Track {
        val avail = visibleLenMs(this)
        val fi = fadeInMs.coerceIn(0, avail)
        return copy(fadeInMs = fi, fadeOutMs = fadeOutMs.coerceIn(0, (avail - fi).coerceAtLeast(0)))
    }
}
