package com.dfox.onion.data

import org.junit.Assert.assertEquals
import org.junit.Test

class StemSelectionTest {
    private fun t(id: String, muted: Boolean = false, solo: Boolean = false, audio: Boolean = true) =
        Track(id = id, name = id, kind = TrackKind.Vocal, audioFile = if (audio) "/$id.wav" else null, muted = muted, solo = solo)

    @Test fun unmutedTracksAllGetStems() {
        assertEquals(listOf("a", "b"), audibleStemTracks(listOf(t("a"), t("b"))).map { it.id })
    }

    @Test fun mutedTracksAreLeftOutOfStems() {
        assertEquals(listOf("a"), audibleStemTracks(listOf(t("a"), t("b", muted = true))).map { it.id })
    }

    @Test fun whenAnyTrackIsSoloedOnlySoloedTracksGetStems() {
        assertEquals(listOf("b"), audibleStemTracks(listOf(t("a"), t("b", solo = true))).map { it.id })
    }

    @Test fun tracksWithoutAudioAreSkipped() {
        assertEquals(listOf("a"), audibleStemTracks(listOf(t("a"), t("b", audio = false))).map { it.id })
    }
}
