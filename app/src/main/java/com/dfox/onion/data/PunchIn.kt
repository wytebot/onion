package com.dfox.onion.data

/**
 * Recording into a lane that already has audio overwrites only the stretch the new take covers, like a punch-in.
 * The take runs from where the playhead was when recording started to where it was when recording stopped. A clip it crosses is split at
 * both spots: what lies before the start stays, what lies beyond the end stays as its own clip, and the part in between is replaced by the new clip.
 */
object PunchIn {
    /** A remnant shorter than this is dropped instead of leaving a sliver of a clip. */
    const val MIN_KEEP_MS = 30

    /** The length of the part of a clip that plays, in ms. */
    fun windowMs(t: Track): Int = ((t.durationSec * 1000f).toInt() - t.trimStartMs - t.trimEndMs).coerceAtLeast(0)

    /**
     * Puts [clip] into [lane] and cuts every other audio clip of that lane that it overlaps. [clip] must already be placed
     * (offsetMs, durationSec, audioFile) and carry the lane. Clips in other lanes are untouched. The new clip goes after the
     * lane's last clip so a lane stays together in the list.
     */
    fun overwrite(tracks: List<Track>, lane: String, clip: Track, newId: () -> String = { uid() }): List<Track> {
        val start = clip.offsetMs
        val end = start + windowMs(clip)
        val out = ArrayList<Track>(tracks.size + 2)
        var lastInLane = -1
        for (t in tracks) {
            if (t.lane != lane || t.audioFile == null) { out.add(t); if (t.lane == lane) lastInLane = out.lastIndex; continue }
            val cs = t.offsetMs
            val ce = cs + windowMs(t)
            if (ce <= start || cs >= end) { out.add(t.copy(laneId = lane)); lastInLane = out.lastIndex; continue }   // not touched
            val keepLeft = start - cs >= MIN_KEEP_MS
            val keepRight = ce - end >= MIN_KEEP_MS
            if (keepLeft) {
                out.add(t.copy(laneId = lane, trimEndMs = t.trimEndMs + (ce - start), fadeOutMs = 0))
                lastInLane = out.lastIndex
            }
            if (keepRight) {
                out.add(t.copy(
                    id = if (keepLeft) newId() else t.id, name = if (keepLeft) "${t.name} (part 2)" else t.name, laneId = lane,
                    offsetMs = end, trimStartMs = t.trimStartMs + (end - cs), fadeInMs = 0,
                ))
                lastInLane = out.lastIndex
            }
            // Fully covered: the clip is simply replaced by the new one.
        }
        out.add(if (lastInLane >= 0) lastInLane + 1 else out.size, clip.copy(laneId = lane))
        return out
    }
}
