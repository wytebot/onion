package com.dfox.onion.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeScaleTest {
    @Test fun rangeIsMinus48ToPlus18Db() {
        assertEquals(0f, VolumeScale.dbToLinear(-48f), 0f)
        assertEquals(1f, VolumeScale.dbToLinear(0f), 1e-6f)
        assertEquals(VolumeScale.MAX_LINEAR, VolumeScale.dbToLinear(18f), 1e-4f)
        assertEquals(VolumeScale.MAX_LINEAR, VolumeScale.dbToLinear(30f), 1e-4f)
    }
    @Test fun roundTripsAndClamps() {
        for (db in listOf(-40f, -12f, -3f, 0f, 4.5f, 9f, 15f, 18f)) assertEquals(db, VolumeScale.linearToDb(VolumeScale.dbToLinear(db)), 0.01f)
        assertEquals(VolumeScale.MAX_LINEAR, VolumeScale.clamp(50f), 0f)
        assertEquals(0f, VolumeScale.clamp(-1f), 0f)
        assertEquals(1f, VolumeScale.clamp(Float.NaN), 0f)
    }
    @Test fun readoutStopsAt94Db() {
        assertEquals("94 dB", VolumeScale.label(VolumeScale.MAX_LINEAR))
        assertEquals("94 dB", VolumeScale.label(50f))
        assertEquals("76 dB", VolumeScale.label(1f))
        assertEquals("0 dB", VolumeScale.label(0f))
    }
    @Test fun oldProjectsKeepTheirLevel() = assertEquals(1f, VolumeScale.clamp(1f), 0f)   // stored volumes are linear, unchanged

    @Test fun clipVolumeStacksOnTheLayerFaderUpToPlus36Db() {
        assertEquals(1f, VolumeScale.effective(1f, 1f), 1e-6f)
        assertEquals(VolumeScale.dbToLinear(3f) * VolumeScale.dbToLinear(-6f), VolumeScale.effective(VolumeScale.dbToLinear(3f), VolumeScale.dbToLinear(-6f)), 1e-5f)
        assertEquals(VolumeScale.MAX_TRACK_LINEAR, VolumeScale.effective(VolumeScale.MAX_LINEAR, VolumeScale.MAX_LINEAR), 1e-4f)
        assertEquals(0f, VolumeScale.effective(1f, 0f), 0f)
    }

    @Test fun aClipAloneChangesOnlyItsOwnGain() {
        val a = Track(name = "a", kind = TrackKind.Vocal, laneId = "L", volume = 1f)
        val b = Track(name = "b", kind = TrackKind.Vocal, laneId = "L", volume = 1f)
        val louder = a.copy(clipVolume = VolumeScale.dbToLinear(6f))
        assertEquals(VolumeScale.dbToLinear(6f), louder.effectiveVolume, 1e-5f)
        assertEquals(1f, b.effectiveVolume, 1e-6f)
    }
}
