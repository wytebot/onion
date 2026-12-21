package com.dfox.onion.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatEffectsTest {
    private val on = EffectState(enabled = true, amount = 60)

    @Test fun aBeatUsesNoEffectsEvenIfSomehowStored() {
        val beat = Track(name = "Beat", kind = TrackKind.Beat, effects = mapOf("reverb" to on, "bass" to on))
        assertTrue(beat.audibleEffects.isEmpty())
    }

    @Test fun aVocalKeepsItsEffects() {
        val vocal = Track(name = "Vocal", kind = TrackKind.Vocal, effects = mapOf("reverb" to on))
        assertEquals(vocal.effects, vocal.audibleEffects)
    }

    @Test fun aNewBeatStartsWithNoEffects() {
        assertTrue(Track(name = "Beat", kind = TrackKind.Beat).audibleEffects.isEmpty())
    }
}
