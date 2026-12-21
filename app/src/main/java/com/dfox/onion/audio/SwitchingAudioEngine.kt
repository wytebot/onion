package com.dfox.onion.audio

import com.dfox.onion.data.Project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Keeps the UI responsive while Oboe opens its Android streams on a worker thread.
 * The temporary delegate never simulates audio; calls are replayed into the real engine
 * when it is installed.
 */
class SwitchingAudioEngine : AudioEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var delegate: AudioEngine = StubAudioEngine()
    private val _state = MutableStateFlow(EngineState(engineName = "Starting native audio…"))
    override val state: StateFlow<EngineState> = _state
    private var stateJob: Job? = null
    private var lastProject: Project? = null
    private var monitor = false
    private var monitorVolume = 1f
    private var sonicProfile = 0
    private var sonicStrength = 0.65f
    private var monitorFx: Map<String, com.dfox.onion.data.EffectState> = emptyMap()
    private var metronome = false
    private var bpm = 120
    private var latency: Float? = null
    private var routeLatency = 0f

    init { observe(delegate) }

    private fun observe(engine: AudioEngine) {
        stateJob?.cancel()
        stateJob = scope.launch { engine.state.collect { _state.value = it } }
    }

    fun install(engine: AudioEngine) {
        val old = delegate
        delegate = engine
        observe(engine)
        old.release()
        monitor.let(engine::setMonitor)
        engine.setMonitorVolume(monitorVolume)
        engine.setMonitorTune(tuneStrength, tuneMask)
        engine.setSonicProfile(sonicProfile, sonicStrength)
        engine.setMonitorEffects(monitorFx)
        engine.setMetronome(metronome, bpm)
        engine.setLatencyMs(latency)
        engine.setRouteLatencyMs(routeLatency)
        lastProject?.let(engine::load)
    }

    override fun load(project: Project) { lastProject = project; delegate.load(project) }
    override fun update(project: Project) { lastProject = project; delegate.update(project) }
    override fun play() = delegate.play()
    override fun pause() = delegate.pause()
    override fun stop() = delegate.stop()
    override fun seek(sec: Float) = delegate.seek(sec)
    override fun startRecording(outputDir: java.io.File, monitor: Boolean, startSec: Float): Boolean = delegate.startRecording(outputDir, monitor, startSec)
    override fun setMonitor(on: Boolean) { monitor = on; delegate.setMonitor(on) }
    private var tuneStrength = 0f
    private var tuneMask = 0xFFF
    override fun setMonitorTune(strength: Float, scaleMask: Int) { tuneStrength = strength; tuneMask = scaleMask; delegate.setMonitorTune(strength, scaleMask) }
    override fun setMonitorVolume(v: Float) { monitorVolume = v; delegate.setMonitorVolume(v) }
    override fun setSonicProfile(profile: Int, strength: Float) { sonicProfile = profile; sonicStrength = strength; delegate.setSonicProfile(profile, strength) }
    override fun outputDeviceId(): Int = delegate.outputDeviceId()
    override fun startMonitor(): Boolean = delegate.startMonitor()
    override fun stopMonitor() = delegate.stopMonitor()
    override fun setMonitorEffects(effects: Map<String, com.dfox.onion.data.EffectState>) { monitorFx = effects; delegate.setMonitorEffects(effects) }
    override fun setMetronome(on: Boolean, bpm: Int) { metronome = on; this.bpm = bpm; delegate.setMetronome(on, bpm) }
    override fun stopRecording(): RecordedTake = delegate.stopRecording()
    override suspend fun calibrate(): Float? = delegate.calibrate()
    override fun setLatencyMs(ms: Float?) { latency = ms; delegate.setLatencyMs(ms) }
    override fun setRouteLatencyMs(ms: Float) { routeLatency = ms; delegate.setRouteLatencyMs(ms) }
    override fun release() { stateJob?.cancel(); scope.cancel(); delegate.release() }
}
