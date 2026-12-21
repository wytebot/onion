package com.dfox.onion.audio

import com.dfox.onion.data.TrackKind

/**
 * Loudness targets (gated RMS, dBFS) for the native auto-level stage, see cpp/loudness.h.
 * Each track is lifted once, when it loads, toward its target. A quiet mic take or instrumental comes up to a strong level;
 * a hot mastered beat is turned down a little (kMaxBeatCutDb). Vocals are never turned down. The fader works on top of the lift.
 * The vocal sits a little above the beat so it stays in front; a choir voice is one of a stack and is lifted less.
 * The values mirror kVocalTargetDb / kBeatTargetDb / kChoirTargetDb in loudness.h.
 */
object AutoLevel {
    fun targetDb(kind: TrackKind): Float = when (kind) {
        TrackKind.Vocal -> -14f
        TrackKind.Beat -> -15f
        TrackKind.Choir -> -19f
    }
    /** Bumped when the level stage changes, so previews rendered by an older build are not reused (see renderKey). */
    const val VERSION = 2
}
