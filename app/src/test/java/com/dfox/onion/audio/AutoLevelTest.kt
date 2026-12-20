package com.dfox.onion.audio

import com.dfox.onion.data.TrackKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoLevelTest {
    @Test fun vocalSitsAboveBeatAndBeatAboveChoirVoice() {
        assertTrue(AutoLevel.targetDb(TrackKind.Vocal) > AutoLevel.targetDb(TrackKind.Beat))
        assertTrue(AutoLevel.targetDb(TrackKind.Beat) > AutoLevel.targetDb(TrackKind.Choir))
    }

    @Test fun everyTargetIsLoudButLeavesHeadroom() {
        for (k in TrackKind.values()) assertTrue("$k", AutoLevel.targetDb(k) in -24f..-10f)
    }

    // Must match kVocalTargetDb / kBeatTargetDb / kChoirTargetDb in cpp/loudness.h.
    @Test fun targetsMatchTheNativeConstants() {
        assertEquals(-14f, AutoLevel.targetDb(TrackKind.Vocal), 0f)
        assertEquals(-15f, AutoLevel.targetDb(TrackKind.Beat), 0f)
        assertEquals(-19f, AutoLevel.targetDb(TrackKind.Choir), 0f)
    }
}
