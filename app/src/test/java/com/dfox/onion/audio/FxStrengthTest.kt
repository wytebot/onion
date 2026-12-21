package com.dfox.onion.audio

import com.dfox.onion.data.EffectState
import org.junit.Assert.assertEquals
import org.junit.Test

class FxStrengthTest {
    private fun args(amount: Int, key: String, mix: Int? = null) = OboeAudioEngine.fxArgs(EffectState(enabled = true, amount = amount, mix = mix), key)

    @Test fun amountAndMixAreBoosted() {
        for (v in 0..100 step 5) {
            assertEquals(OboeAudioEngine.strong(v), args(v, "reverb").amount, 0f)
            assertEquals(OboeAudioEngine.strong(v), args(50, "reverb", v).mix, 0f)
        }
    }
    @Test fun anUnsetMixIsTheOneTheFxPageShows() {
        assertEquals(OboeAudioEngine.strong(14), args(50, "reverb").mix, 0f)
        assertEquals(OboeAudioEngine.strong(25), args(50, "spring").mix, 0f)
        assertEquals(-1f, args(50, "compressor").mix, 0f)
    }
}
