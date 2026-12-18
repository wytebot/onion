package com.dfox.onion.audio

import com.dfox.onion.data.Project
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.sin

/**
 * Placeholder engine: runs a transport clock and a fake input meter so every screen can be built and tested.
 * It produces NO sound and records NO audio. Replaced by the Oboe engine in milestone 2.
 */
class StubAudioEngine : AudioEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(EngineState(engineName = "Audio unavailable — native engine failed to start"))
    override val state: StateFlow<EngineState> = _state
    private var length = 0f
    private var clock: Job? = null
    private var recStart = 0L

    override fun load(project: Project) { length = project.lengthSec; stop() }
    override fun update(project: Project) { length = project.lengthSec }
    override fun setMonitor(on: Boolean) {}
    override fun setMetronome(on: Boolean, bpm: Int) {}

    private fun tick(recording: Boolean) {
        clock?.cancel()
        clock = scope.launch {
            var last = System.nanoTime()
            while (isActive) {
                delay(33)
                val now = System.nanoTime(); val dt = (now - last) / 1e9f; last = now
                _state.update { s ->
                    val pos = s.positionSec + dt
                    if (!recording && length > 0f && pos >= length) { clock?.cancel(); s.copy(playing = false, positionSec = 0f) }
                    else s.copy(positionSec = pos, inputLevel = if (recording) (0.35f + 0.3f * sin(pos * 9f)).coerceIn(0f, 1f) else 0f)
                }
            }
        }
    }

    // Never simulate audio progress: a missing native engine must be visible, not look like a working studio.
    override fun play() { }
    override fun pause() { }
    override fun stop() { _state.update { it.copy(playing = false, recording = false, positionSec = 0f, inputLevel = 0f) } }
    override fun seek(sec: Float) { }

    override fun startRecording(outputDir: java.io.File, monitor: Boolean): Boolean = false

    override fun stopRecording(): RecordedTake = RecordedTake(file = null, durationSec = 0f)

    override suspend fun calibrate(): Float? = null
    override fun setLatencyMs(ms: Float?) {}
    override suspend fun exportMix(out: java.io.File): Float? = null
    override suspend fun exportStem(trackId: String, out: java.io.File): Float? = null
    override fun release() { scope.cancel() }
}
