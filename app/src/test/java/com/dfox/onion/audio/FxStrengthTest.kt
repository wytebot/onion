package com.dfox.onion.audio

import com.dfox.onion.data.EffectState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FxStrengthTest {
    private fun amt(raw: Int, key: String) = OboeAudioEngine.fxArgs(EffectState(enabled = true, amount = raw), key).amount

    @Test fun aSmallControlValueIsAlreadyHeavy() {
        assertTrue(amt(20, "reverb") >= 55f)
        assertTrue(amt(50, "echo") >= 75f)
        assertEquals(100f, amt(100, "saturation"), 0f)
        assertEquals(0f, amt(0, "reverb"), 0f)
    }
    @Test fun strengthRisesMonotonically() {
        var last = -1f
        for (v in 0..100 step 5) { val a = amt(v, "chorus"); assertTrue(a >= last); last = a }
    }
    @Test fun theTopOfTheSliderStillChangesTheSound() {
        for (key in listOf("reverb", "echo", "saturation", "ringRobot", "autopan", "eq"))
            assertTrue(key, amt(80, key) < amt(100, key) && amt(90, key) < amt(100, key))
        assertTrue(amt(95, "reverb") > amt(85, "reverb"))
    }
    @Test fun pitchAndFrequencyEffectsKeepTheGentlerCurve() {
        for (key in listOf("ringRobot", "ringBell", "sweepLow", "voiceHigh", "autowah", "highpass"))
            assertTrue(key, amt(50, key) < amt(50, "reverb"))
    }
}
