package com.dfox.onion.audio

import com.dfox.onion.data.TrackKind
import com.dfox.onion.data.RAW_VOCALS
import com.dfox.onion.data.EFFECTS
import com.dfox.onion.data.Project
import com.dfox.onion.data.effectiveVolume
import com.dfox.onion.data.audibleEffects
import com.dfox.onion.data.playbackFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File

/**
 * Offline renders for export and preview. Each render gets its own native context (see offline.h). It never loads
 * into, stops, or shares track state with the live Studio engine, so playback and recording keep running during a
 * render. Every render starts from fresh DSP state.
 *
 * The native work is blocking, so it runs on IO. Callers serialize heavy renders with AudioHost.renderLock.
 */
object OfflineRenderer {
    /** Renders the whole mix to a stereo 16-bit WAV. Returns its length in seconds, or null if it couldn't be rendered. */
    suspend fun renderMix(project: Project, rate: Int, out: File): Float? = withContext(Dispatchers.IO) {
        val len = runCatching {
            session(project, rate)?.use { s -> NativeBridge.nOfflineRenderMix(s.handle, out.absolutePath) }
        }.getOrNull()?.takeIf { it > 0f } ?: return@withContext null
        cropped(project, out, len)
    }

    /** Renders one track alone, padded to the full mix length, so stems line up with the mix. Seconds, or null. */
    suspend fun renderStem(project: Project, rate: Int, trackId: String, out: File): Float? = withContext(Dispatchers.IO) {
        val len = runCatching {
            session(project, rate)?.use { s -> NativeBridge.nOfflineRenderStem(s.handle, trackId, out.absolutePath) }
        }.getOrNull()?.takeIf { it > 0f } ?: return@withContext null
        cropped(project, out, len)
    }

    /** The project crop: the cropped audio is removed from the file, so it never reaches an export or preview. */
    private fun cropped(project: Project, out: File, len: Float): Float? {
        if (project.cropStartMs == null && project.cropEndMs == null) return len
        return WavCrop.trim(out, project.cropStartMs ?: 0, project.cropEndMs)
    }

    private class Session(val handle: Long) : Closeable {
        override fun close() = NativeBridge.nOfflineDestroy(handle)
    }

    /**
     * Builds the native context for [project]: every track that has audio, with its clip edits, automation and
     * effects. Returns null if any track's audio can't be loaded or baked, rather than rendering a mix without it.
     */
    private fun session(project: Project, rate: Int): Session? {
        val s = Session(NativeBridge.nOfflineCreate(rate))
        NativeBridge.nOfflineSetTempo(s.handle, project.bpm)   // tempo-synced echo needs the project tempo too
        NativeBridge.nOfflineSetKeyBlend(s.handle, KeyBlend.strength, KeyBlend.mask(project.musicalKey, project.scale))
        try {
            for (t in project.tracks) {
                val source = t.playbackFile ?: continue
                val file = OboeAudioEngine.ensureBaked(project, t, source)   // waits for the bake: never render unbaked audio
                if (file == null || !NativeBridge.nOfflineSetTrack(s.handle, t.id, file, t.effectiveVolume, t.pan, t.muted, t.solo, t.offsetMs)) {
                    s.close(); return null
                }
                NativeBridge.nOfflineSetBalance(s.handle, t.id, !RAW_VOCALS && t.kind == TrackKind.Vocal)
                NativeBridge.nOfflineSetStudioMic(s.handle, t.id, !RAW_VOCALS && t.kind != TrackKind.Beat)
                NativeBridge.nOfflineSetAutoLevel(s.handle, t.id, AutoLevel.targetDb(t.kind))   // same lift as live playback, so the export sounds like the preview
                NativeBridge.nOfflineSetClipEdit(s.handle, t.id, t.trimStartMs, t.trimEndMs, t.fadeInMs, t.fadeOutMs)
                NativeBridge.nOfflineSetAutomation(s.handle, t.id, t.automationEnabled, t.automationStartVolume, t.automationEndVolume)
                for (def in EFFECTS) {
                    if (def.key == "pitch") continue          // baked into the audio file, see ensureBaked
                    val st = t.audibleEffects[def.key] ?: continue
                    val fx = OboeAudioEngine.fxArgs(st, def.key)
                    NativeBridge.nOfflineSetFx(s.handle, t.id, def.key, fx.enabled, fx.amount, fx.mix, fx.preset)
                }
            }
            return s
        } catch (e: Throwable) {
            s.close()
            throw e
        }
    }
}
