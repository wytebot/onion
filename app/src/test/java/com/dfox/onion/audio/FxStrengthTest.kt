package com.dfox.onion.audio

import com.dfox.onion.data.EffectState
import org.junit.Assert.assertEquals
import org.junit.Test

class FxStrengthTest {
    private fun args(amount: Int, key: String, mix: Int? = null) = OboeAudioEngine.fxArgs(EffectState(enabled = true, amount = amount, mix = mix), key)

    @Test fun amountAndMixReachTheDspUnchanged() {
        for (v in 0..100 step 5) {
            assertEquals(v.toFloat(), args(v, "reverb").amount, 0f)
            assertEquals(v.toFloat(), args(50, "reverb", v).mix, 0f)
        }
    }
    @Test fun anUnsetMixIsTheOneTheFxPageShows() {
        assertEquals(14f, args(50, "reverb").mix, 0f)
        assertEquals(25f, args(50, "spring").mix, 0f)
        assertEquals(-1f, args(50, "compressor").mix, 0f)
    }
}
