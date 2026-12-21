package com.dfox.onion.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProEffectsTest {
    @Test fun exactlySeventeenRackEffectsArePro() {
        assertEquals(17, EFFECTS.count { it.pro })
    }

    @Test fun proEffectManifestFollowsWhetherEffectIsEnabled() {
        val effect = EFFECTS.first { it.pro }
        val track = Track(
            id = "track", name = "Vocal", kind = TrackKind.Vocal, durationSec = 1f, audioFile = "take.wav",
            effects = mapOf(effect.key to EffectState(enabled = true))
        ).withPremium("effect:${effect.key}", effect.name, PremiumKind.Effect)

        assertTrue(track.reconciledPremium().premiumUses.any { it.id == "effect:${effect.key}" })
        val off = track.copy(effects = mapOf(effect.key to EffectState(enabled = false))).reconciledPremium()
        assertFalse(off.premiumUses.any { it.id == "effect:${effect.key}" })
    }

    @Test fun enabledProEffectIsRecordedEvenWithoutARow() {
        val effect = EFFECTS.first { it.pro }
        val track = Track(id = "t", name = "Vocal", kind = TrackKind.Vocal, effects = mapOf(effect.key to EffectState(enabled = true)))
        assertTrue(track.reconciledPremium().premiumUses.any { it.id == "effect:${effect.key}" })
    }

    @Test fun bakedRowSurvivesReconcile() {
        val rows = listOf(PremiumUse("render:x", "Denoise", PremiumKind.Render, 1L)).baked()
        val track = Track(id = "t", name = "Vocal", kind = TrackKind.Vocal, premiumUses = rows)
        assertTrue(track.reconciledPremium().premiumUses.isNotEmpty())
    }
}
