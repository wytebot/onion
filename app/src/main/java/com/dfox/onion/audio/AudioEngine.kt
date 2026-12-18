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
    fun startRecording(outputDir: java.io.File, monitor: Boolean): Boolean
    fun setMonitor(on: Boolean)
    fun setMetronome(on: Boolean, bpm: Int)
    /** Stops capture and returns the take that was written. */
    fun stopRecording(): RecordedTake
    /** Measures the output+input round trip with a few clicks (needs the speaker to reach the mic). Returns ms, or null if it couldn't hear them. Suspends off the main thread. */
    suspend fun calibrate(): Float?
    /** Trims this many ms from the head of new takes; null = automatic estimate. */
    fun setLatencyMs(ms: Float?)
    /** Renders the loaded project's tracks (with volume, pan, mute, solo, offsets) to a stereo WAV. Returns its length in seconds, or null. */
    suspend fun exportMix(out: java.io.File): Float?
    /** Renders one track alone, padded to the full mix length, so stems line up with the mix. Returns its length in seconds, or null. */
    suspend fun exportStem(trackId: String, out: java.io.File): Float?
    fun release()
}
