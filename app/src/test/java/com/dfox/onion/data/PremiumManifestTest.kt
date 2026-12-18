package com.dfox.onion.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PremiumManifestTest {
    private fun track(id: String = "t1") = Track(id = id, name = "Vocal", kind = TrackKind.Vocal, audioFile = "/a.wav")
    private fun project(vararg t: Track, legacy: List<PremiumUse> = emptyList()) = Project(name = "p", tracks = t.toList(), premiumLegacy = legacy)
    private val deepThump = PHONE_PRO_CARDS.first { it.name == "Deep Thump" }
    private val hardLeft = PHONE_PRO_CARDS.first { it.name == "Hard Left" }

    private fun withCard(t: Track, c: PhoneProCard): Track {
        val fx = t.effects.toMutableMap()
        c.levels.forEach { (k, a) -> fx[k] = EffectState(true, a, c.presets[k]) }
        return t.copy(effects = fx, pan = c.pan ?: t.pan).withPremium("card:${premiumSlug(c.name)}", c.name, PremiumKind.Chain)
    }

    @Test fun emptyProjectIsNotPremium() = assertFalse(project(track()).premiumUsed)

    @Test fun recordingTwiceBumpsCountNotRows() {
        val t = track().withPremium("render:auto-clean", "Auto Clean", PremiumKind.Render).withPremium("render:auto-clean", "Auto Clean", PremiumKind.Render)
        assertEquals(1, t.premiumUses.size); assertEquals(2, t.premiumUses[0].count)
    }

    @Test fun chainUseSurvivesWhileCardMatchesAndDropsWhenChanged() {
        val t = withCard(track(), deepThump)
        assertTrue(project(t).reconciledPremium().premiumUsed)
        val changed = t.copy(effects = t.effects + ("bass" to EffectState(true, 30, "Warmth")))
        assertFalse(project(changed).reconciledPremium().premiumUsed)
        assertFalse(project(t.copy(effects = emptyMap())).reconciledPremium().premiumUsed)
    }

    @Test fun panCardDropsWhenPanMoves() {
        val t = withCard(track(), hardLeft)
        assertTrue(project(t).reconciledPremium().premiumUsed)
        assertFalse(project(t.copy(pan = 0f)).reconciledPremium().premiumUsed)
    }

    @Test fun renderUseNeedsTheKeptOriginal() {
        val t = track().copy(sourceFile = "/orig.wav").withPremium("render:denoise-voice", "Denoise Voice", PremiumKind.Render)
        assertTrue(project(t).reconciledPremium().premiumUsed)
        assertFalse(project(t.copy(sourceFile = null)).reconciledPremium().premiumUsed)   // reverted take
    }

    @Test fun duplicatedTrackKeepsItsPremiumUse() {
        val t = withCard(track(), deepThump)
        val dup = t.copy(id = "t2")
        val p = project(t, dup).reconciledPremium()
        assertEquals(2, p.premiumManifest.size)
    }

    @Test fun removingTheTrackRemovesTheUse() {
        val t = withCard(track("t1"), deepThump)
        assertFalse(project(track("t2")).premiumUsed)
        assertTrue(project(t, track("t2")).premiumUsed)
    }

    @Test fun legacyRowIsNeverDroppedByReconcile() {
        val p = project(track(), legacy = listOf(legacyPremiumUse(1L))).reconciledPremium()
        assertTrue(p.premiumUsed); assertEquals(listOf("Pro tools (earlier version)"), p.premiumFeatureLabels)
    }

    @Test fun labelsAreDistinctInFirstUseOrder() {
        val a = track("a").copy(sourceFile = "/o.wav").let { it.copy(premiumUses = listOf(PremiumUse("render:x", "Auto Clean", PremiumKind.Render, 5L))) }
        val b = withCard(track("b"), deepThump).let { it.copy(premiumUses = it.premiumUses.map { u -> u.copy(firstUsedAt = 1L) }) }
        assertEquals(listOf("Deep Thump", "Auto Clean"), project(a, b).premiumFeatureLabels)
    }
}
