package com.dfox.onion.audio

import com.dfox.onion.data.Project
import kotlinx.coroutines.flow.StateFlow

data class EngineState(
    val playing: Boolean = false,
    val recording: Boolean = false,
    val positionSec: Float = 0f,
    /** Live input level 0..1 while recording (drives the meter). */
    val inputLevel: Float = 0f,
    val engineName: String = "",
    /** The microphone stream dropped mid-take (unplug, call). The take is already finalised natively; call stopRecording() to collect it. */
    val inputLost: Boolean = false,
    /** The microphone is open only for live monitoring (no take running). */
    val monitoring: Boolean = false,
)

data class RecordedTake(val file: String?, val durationSec: Float)

/**
 * The seam between the UI shell and audio. [OboeAudioEngine] is the real implementation; [StubAudioEngine] is the silent fallback.
 */
interface AudioEngine {
    val state: StateFlow<EngineState>
    /** Opens a project: stops the transport and syncs every track. */
    fun load(project: Project)
    /** Pushes volume/pan/mute/solo/offset/bpm for the open project and loads any new audio files. Cheap; call on every edit. */
    fun update(project: Project)
    fun play()
    fun pause()
    fun stop()
    fun seek(sec: Float)
    /** Returns false if the input device couldn't be opened. */
    /** [startSec] is where on the timeline the take begins (the playhead); everything else plays from there. */
    fun startRecording(outputDir: java.io.File, monitor: Boolean, startSec: Float): Boolean
    fun setMonitor(on: Boolean)
    /** Level of the live monitor only (linear gain). The recorded take is not changed. */
    fun setMonitorTune(strength: Float, scaleMask: Int) {}
    fun setMonitorVolume(v: Float) {}
    /** Output profile: 0 auto/neutral, 1 phone speaker, 2 earpiece, 3 headphones, 4 external speaker. */
    fun setSonicProfile(profile: Int, strength: Float = 0.65f) {}
    fun outputDeviceId(): Int = 0
    /** Opens the mic for live monitoring without recording, so effects can be heard before a take. Blocking: call off the main thread. False if it couldn't open. */
    fun startMonitor(): Boolean = false
    fun stopMonitor() {}
    /** The effects of the layer the next take goes to, heard live through the monitor. */
    fun setMonitorEffects(effects: Map<String, com.dfox.onion.data.EffectState>) {}
    fun setMetronome(on: Boolean, bpm: Int)
    /** Stops capture and returns the take that was written. */
    fun stopRecording(): RecordedTake
    /** Measures the output+input round trip with a few clicks (needs the speaker to reach the mic). Returns ms, or null if it couldn't hear them. Suspends off the main thread. */
    suspend fun calibrate(): Float?
    /** Trims this many ms from the head of new takes; null = automatic estimate. */
    fun setLatencyMs(ms: Float?)
    /** Extra delay (ms) the active output route adds that no stream timestamp can see, e.g. a Bluetooth codec. 0 for wired or speaker. */
    fun setRouteLatencyMs(ms: Float)
    fun release()
}
