package com.dfox.onion.data

/**
 * How many tracks a plan may add to a project. Free: one beat and one layer. Onion Pro: up to 12 layers, the same
 * as the Choir studio's maximum of 12 voices. The beat is not a layer. Existing projects keep what they already have;
 * these limits only stop new tracks from being added. Nothing here grants Pro: the entitlement decides it.
 */
const val FREE_LAYER_LIMIT = 1
const val PRO_LAYER_LIMIT = 12
const val FREE_BEAT_LIMIT = 1

fun layerLimit(isPro: Boolean): Int = if (isPro) PRO_LAYER_LIMIT else FREE_LAYER_LIMIT

/** Vocal and choir tracks. */
fun layerCount(tracks: List<Track>): Int = tracks.count { it.kind != TrackKind.Beat }

/** Layers that can still be added on this plan (never negative). */
fun layerRoom(tracks: List<Track>, isPro: Boolean): Int = (layerLimit(isPro) - layerCount(tracks)).coerceAtLeast(0)

/** Whether a track of [kind] may be added to a project with [tracks] on this plan. */
fun canAddTrack(tracks: List<Track>, kind: TrackKind, isPro: Boolean): Boolean = when (kind) {
    TrackKind.Beat -> isPro || tracks.count { it.kind == TrackKind.Beat } < FREE_BEAT_LIMIT
    else -> layerRoom(tracks, isPro) > 0
}

/** What to tell the user when an add is refused. */
fun trackLimitMessage(kind: TrackKind): String = when {
    kind == TrackKind.Beat -> "Free projects have one beat. Upgrade to Onion Pro to add more"
    else -> "Free projects have one layer. Upgrade to Onion Pro to stack up to $PRO_LAYER_LIMIT layers"
}

const val CHECKING_PLAN_MESSAGE = "Checking your plan… try again in a moment"

/**
 * Null when a track of [kind] may be added. While the plan is still being checked every add is refused with a
 * "checking" message, so a Pro user is never judged on the Free limits before the answer arrives.
 */
fun trackGate(planKnown: Boolean, tracks: List<Track>, kind: TrackKind, isPro: Boolean): String? = when {
    !planKnown -> CHECKING_PLAN_MESSAGE
    canAddTrack(tracks, kind, isPro) -> null
    else -> trackLimitMessage(kind)
}
