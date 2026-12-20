package com.dfox.onion.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoToolsTest {
    private fun track(audio: String? = "a.wav", fadeIn: Int = 0, fadeOut: Int = 0, seconds: Float = 10f, render: TrackRender? = null, fade: Int? = null) =
        Track(name = "Vox", kind = TrackKind.Vocal, durationSec = seconds, audioFile = audio, fadeInMs = fadeIn, fadeOutMs = fadeOut, render = render, autoFadeStrength = fade)

    @Test fun everyOldClipMenuToolHasACard() {
        val keys = AUTO_TOOLS.map { it.key }
        for (k in listOf("autoClean", "denoise", "autoKey", "phoneMic", "repair", "autoLevel", "autoFade")) assertTrue(k, k in keys)
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test fun defaultStrengthsMatchTheOldOneTapButtons() {
        assertEquals(70, autoTool("denoise")!!.defaultStrength)
        assertEquals(80, autoTool("phoneMic")!!.defaultStrength)
        assertEquals(75, autoTool("repair")!!.defaultStrength)
        assertEquals(85, autoTool("autoLevel")!!.defaultStrength)
    }

    @Test fun halfStrengthAutoFadeKeepsTheOldLengths() {
        assertEquals(180 to 260, autoFadeMs(track(), 50))
    }

    @Test fun autoFadeNeverTakesMoreThanAQuarterOfTheClipEach() {
        val (i, o) = autoFadeMs(track(seconds = 1f), 100)
        assertEquals(250, i); assertEquals(250, o)
        assertEquals(0 to 0, autoFadeMs(track(), 0))
    }

    private val render = TrackRender("base.wav", "a.wav", tune = 40, steps = listOf(AutoStep("denoise", 60)))

    @Test fun aPipelineOnlyCountsWhileTheTrackStillPlaysItsRender() {
        assertEquals(60, autoStrengthOf(track("a.wav", render = render), "denoise"))
        assertNull(autoStrengthOf(track("other.wav", render = render), "denoise"))
        assertNull(autoStrengthOf(track("a.wav", render = render), "repair"))
        assertNull(autoStrengthOf(track("a.wav"), "denoise"))
    }

    @Test fun validRenderCarriesTheVoiceStageToo() {
        assertEquals(40, track("a.wav", render = render).validRender()!!.tune)
        assertNull(track("b.wav", render = render).validRender())
    }

    @Test fun autoFadeShowsOnlyWhileTheFadesStillMatch() {
        val (fi, fo) = autoFadeMs(track(), 50)
        assertEquals(50, autoStrengthOf(track(fadeIn = fi, fadeOut = fo, fade = 50), "autoFade"))
        assertNull(autoStrengthOf(track(fadeIn = fi + 40, fadeOut = fo, fade = 50), "autoFade"))
        assertNull(autoStrengthOf(track(fade = 50), "autoFade"))
        assertNull(autoStrengthOf(track(fadeIn = fi, fadeOut = fo), "autoFade"))
    }

    @Test fun theRenderBaseCountsAsReferencedSoCleanupKeepsIt() {
        val p = Project(name = "p", tracks = listOf(track("/x/audio/a.wav", render = TrackRender("/x/audio/polished-1.wav", "/x/audio/a.wav"))))
        val names = OrphanAudio.referencedNames(listOf(p))
        assertEquals(emptyList<String>(), OrphanAudio.orphans(listOf("polished-1.wav", "a.wav"), names))
    }

    @Test fun proRenderToolsAreInTheManifestIds() {
        assertTrue("render:denoise-voice" in AUTO_PREMIUM_IDS)
        assertTrue("render:auto-level" !in AUTO_PREMIUM_IDS)
    }
}
