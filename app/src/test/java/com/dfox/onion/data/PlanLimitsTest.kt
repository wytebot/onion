package com.dfox.onion.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanLimitsTest {
    private fun layers(n: Int) = List(n) { Track(name = "Vocal", kind = TrackKind.Vocal) }
    private val beat = Track(name = "Beat", kind = TrackKind.Beat)

    @Test fun freeHasOneBeatAndOneLayer() {
        assertTrue(canAddTrack(emptyList(), TrackKind.Vocal, isPro = false))
        assertFalse(canAddTrack(layers(1), TrackKind.Vocal, isPro = false))
        assertTrue(canAddTrack(emptyList(), TrackKind.Beat, isPro = false))
        assertFalse(canAddTrack(listOf(beat), TrackKind.Beat, isPro = false))
    }

    @Test fun choirRoomOnFree() {
        assertEquals(0, layerRoom(layers(1), isPro = false))
        assertEquals(1, layerRoom(emptyList(), isPro = false))
    }

    @Test fun proStacksUpToTwelveLayers() {
        assertEquals(12, layerLimit(isPro = true))
        assertTrue(canAddTrack(layers(11), TrackKind.Choir, isPro = true))
        assertFalse(canAddTrack(layers(12), TrackKind.Vocal, isPro = true))
        assertEquals(3, layerRoom(layers(9), isPro = true))
    }

    @Test fun beatsDoNotCountAsLayers() {
        val withBeats = listOf(beat, beat, beat) + layers(11)
        assertEquals(1, layerRoom(withBeats, isPro = true))
        assertEquals(11, layerCount(withBeats))
        assertTrue(canAddTrack(withBeats, TrackKind.Beat, isPro = true))
    }

    @Test fun existingProjectsKeepTheirLayersButCannotGrow() {
        // A lapsed Pro project with more layers than Free allows keeps them; it just cannot add more.
        assertEquals(0, layerRoom(layers(5), isPro = false))
        assertFalse(canAddTrack(layers(5), TrackKind.Vocal, isPro = false))
    }

    @Test fun nothingIsJudgedBeforeThePlanIsKnown() {
        // A Pro user whose server answer is still pending must not be told they are on the Free limits.
        assertEquals(CHECKING_PLAN_MESSAGE, trackGate(planKnown = false, tracks = layers(3), kind = TrackKind.Vocal, isPro = true))
        assertEquals(CHECKING_PLAN_MESSAGE, trackGate(planKnown = false, tracks = emptyList(), kind = TrackKind.Vocal, isPro = false))
    }

    @Test fun onceKnownTheGateFollowsThePlan() {
        assertNull(trackGate(planKnown = true, tracks = layers(3), kind = TrackKind.Vocal, isPro = true))
        assertEquals(trackLimitMessage(TrackKind.Vocal), trackGate(planKnown = true, tracks = layers(1), kind = TrackKind.Vocal, isPro = false))
        assertNull(trackGate(planKnown = true, tracks = emptyList(), kind = TrackKind.Vocal, isPro = false))
    }
}
