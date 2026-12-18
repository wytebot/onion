package com.dfox.onion.audio

import com.dfox.onion.data.EffectState
import com.dfox.onion.data.Project
import com.dfox.onion.data.Track
import com.dfox.onion.data.TrackKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class RenderKeyTest {
    private val base = Track(id = "t1", name = "Vocal", kind = TrackKind.Vocal, audioFile = "/a.wav")
    private fun project(vararg t: Track, name: String = "Song") = Project(id = "p", name = name, tracks = t.toList())

    @Test fun renamingTheProjectKeepsTheKey() {
        assertEquals(renderKey(project(base, name = "One")), renderKey(project(base, name = "Two")))
    }

    @Test fun renamingATrackKeepsTheKey() {
        assertEquals(renderKey(project(base)), renderKey(project(base.copy(name = "Lead"))))
    }

    @Test fun soundChangingEditsChangeTheKey() {
        val k = renderKey(project(base))
        assertNotEquals(k, renderKey(project(base.copy(volume = 0.8f))))
        assertNotEquals(k, renderKey(project(base.copy(pan = -0.3f))))
        assertNotEquals(k, renderKey(project(base.copy(muted = true))))
        assertNotEquals(k, renderKey(project(base.copy(offsetMs = 120))))
        assertNotEquals(k, renderKey(project(base.copy(trimStartMs = 50))))
        assertNotEquals(k, renderKey(project(base.copy(fadeOutMs = 400))))
        assertNotEquals(k, renderKey(project(base.copy(automationEnabled = true, automationEndVolume = 0.2f))))
        assertNotEquals(k, renderKey(project(base.copy(effects = mapOf("reverb" to EffectState(true, 40))))))
    }

    @Test fun differentAudioFileChangesTheKey() {
        assertNotEquals(renderKey(project(base)), renderKey(project(base.copy(audioFile = "/b.wav"))))
    }
}
