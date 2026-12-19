package com.dfox.onion.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrphanAudioTest {
    private val referenced = setOf("take-1.wav", "polished-a.wav")

    @Test fun referencedAndDerivedFilesAreKept() {
        val names = listOf("take-1.wav", "take-1.wav.fx-1a2b.wav", "take-1.wav.r44100.v2.cache.wav", "take-1.wav.fx-1a2b.wav.r44100.v2.cache.wav", "polished-a.wav")
        assertEquals(emptyList<String>(), OrphanAudio.orphans(names, referenced))
    }

    @Test fun unreferencedTakesAndTheirDerivativesAreOrphans() {
        val names = listOf("take-1.wav", "take-0.wav", "take-0.wav.fx-ff.wav", "take-0.wav.r48000.v2.cache.wav", "choir-x.wav")
        assertEquals(listOf("take-0.wav", "take-0.wav.fx-ff.wav", "take-0.wav.r48000.v2.cache.wav", "choir-x.wav"), OrphanAudio.orphans(names, referenced))
    }

    @Test fun nonWavFilesAreNeverTouched() {
        assertEquals(emptyList<String>(), OrphanAudio.orphans(listOf("notes.txt", "take-9.wav.tmp"), referenced))
    }

    @Test fun baseOfFollowsOneStep() {
        assertEquals("a.wav", OrphanAudio.baseOf("a.wav.fx-1f.wav"))
        assertEquals("a.wav", OrphanAudio.baseOf("a.wav.r48000.v2.cache.wav"))
        assertNull(OrphanAudio.baseOf("a.wav"))
    }

    @Test fun historySnapshotsKeepTheirAudio() {
        val old = Project(name = "p", tracks = listOf(Track(name = "t", kind = TrackKind.Vocal, audioFile = "/x/audio/p/old-take.wav", sourceFile = "/x/audio/p/orig.wav")))
        val names = OrphanAudio.referencedNames(listOf(old))
        assertEquals(setOf("old-take.wav", "orig.wav"), names)
    }
}
