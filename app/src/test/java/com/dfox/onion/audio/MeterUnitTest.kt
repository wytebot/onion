package com.dfox.onion.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class MeterUnitTest {
    @Test fun silenceIsZero() = assertEquals(0f, OboeAudioEngine.meterUnit(0f), 0.001f)
    @Test fun fullScaleIsOne() = assertEquals(1f, OboeAudioEngine.meterUnit(1f), 0.001f)
    @Test fun minusSixDbIsNearTop() = assertEquals(0.9f, OboeAudioEngine.meterUnit(0.501f), 0.01f)
    @Test fun quietVoiceStillMoves() {
        val quiet = OboeAudioEngine.meterUnit(0.01f)   // -40 dB
        assertEquals(0.333f, quiet, 0.01f)
    }
}
