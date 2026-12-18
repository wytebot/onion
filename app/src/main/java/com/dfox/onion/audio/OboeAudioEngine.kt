package com.dfox.onion.audio

import android.util.Log
import com.dfox.onion.data.Project
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Real engine: C++ Oboe output (mixing) + input (recording) behind the same [AudioEngine] interface the stub used.
 * Create with [create]; it returns null if the native library or the audio device can't be opened, so the caller can fall back.
 */
class OboeAudioEngine private constructor(private var handle: Long) : AudioEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "onion-loader") }
    private val loader = exec.asCoroutineDispatcher()

    private val _state = MutableStateFlow(EngineState(engineName = NativeBridge.nInfo(handle)))
    override val state: StateFlow<EngineState> = _state

    /** trackId -> file the native side was last asked to load. Touched on the main thread only. */
    private val loaded = HashMap<String, String>()
    /** trackId|effectKey -> last settings sent to the native chain (main thread only). */
    private val fxSent = HashMap<String, String>()
    private var poller: Job? = null
    @Volatile private var playQueued = false
    @Volatile private var transportGeneration = 0
    /** trackId -> derived file currently being rendered (pitch / voice effects bake the audio offline). */
    private val baking = HashMap<String, String>()
    private var lastProject: Project? = null
    private var recFile: File? = null
    private var metronomeOn = false
    private var bpm = 120

    companion object {
        private const val TAG = "OboeAudioEngine"
        fun create(): OboeAudioEngine? = try {
            val h = NativeBridge.nCreate()
            if (h == 0L) null else OboeAudioEngine(h)
        } catch (t: Throwable) {
            Log.e(TAG, "native engine unavailable", t); null
        }
    }

    override fun load(project: Project) {
        stop()
        update(project)
    }

    override fun update(project: Project) {
        val h = handle.takeIf { it != 0L } ?: return
        bpm = project.bpm
        NativeBridge.nSetMetronome(h, metronomeOn, bpm)
        val ids = project.tracks.mapTo(HashSet()) { it.id }
        for (gone in loaded.keys.filter { it !in ids }) {
            loaded.remove(gone)
            exec.execute { NativeBridge.nRemoveTrack(h, gone) }   // same thread as loads, so order is kept
        }
        lastProject = project
        for (t in project.tracks) {
            val source = t.audioFile ?: continue
            val file = resolveAudio(project, t, source)
            if (loaded[t.id] == file) {
                scope.launch(loader) { NativeBridge.nUpdateTrack(h, t.id, t.volume, t.pan, t.muted, t.solo, t.offsetMs); NativeBridge.nSetClipEdit(h, t.id, t.trimStartMs, t.trimEndMs, t.fadeInMs, t.fadeOutMs); NativeBridge.nSetAutomation(h, t.id, t.automationEnabled, t.automationStartVolume, t.automationEndVolume) }
            } else {
                loaded[t.id] = file
                fxSent.keys.removeAll { it.startsWith("${t.id}|") }
                scope.launch(loader) {
                    val ok = NativeBridge.nSetTrack(h, t.id, file, t.volume, t.pan, t.muted, t.solo, t.offsetMs)
                    if (ok) { NativeBridge.nSetClipEdit(h, t.id, t.trimStartMs, t.trimEndMs, t.fadeInMs, t.fadeOutMs); NativeBridge.nSetAutomation(h, t.id, t.automationEnabled, t.automationStartVolume, t.automationEndVolume) }
                    if (!ok) Log.e(TAG, "failed to load ${t.name} from $file")
                }
            }
            pushEffects(h, t)   // queued after the load/update above, so the native track exists when it runs
        }
    }

    override fun play() {
        val h = handle.takeIf { it != 0L } ?: return
        if (_state.value.recording || playQueued) return
        playQueued = true
        val generation = ++transportGeneration
        // nPlay prefetches mapped audio pages; do that away from Compose's UI thread.
        scope.launch(loader) {
            val started = NativeBridge.nPlay(h)
            withContext(Dispatchers.Main.immediate) {
                playQueued = false
                if (handle != h || generation != transportGeneration) return@withContext
                if (started) { _state.update { it.copy(playing = true) }; startPoller() }
            }
        }
    }

    override fun pause() {
        val h = handle.takeIf { it != 0L } ?: return
        ++transportGeneration
        poller?.cancel()
        _state.update { it.copy(playing = false) }
        scope.launch(loader) {
            NativeBridge.nPause(h)
            val pos = NativeBridge.nPosition(h)
            withContext(Dispatchers.Main.immediate) { if (handle == h) _state.update { it.copy(playing = false, positionSec = pos) } }
        }
    }

    override fun stop() {
        val h = handle.takeIf { it != 0L } ?: return
        if (_state.value.recording) { return } // recording finalisation is explicitly dispatched to IO by the ViewModel
        ++transportGeneration
        poller?.cancel()
        _state.update { it.copy(playing = false, positionSec = 0f, inputLevel = 0f) }
        scope.launch(loader) { NativeBridge.nStop(h) }
    }

    override fun seek(sec: Float) {
        val h = handle.takeIf { it != 0L } ?: return
        val safe = sec.coerceAtLeast(0f)
        _state.update { it.copy(positionSec = safe) }
        scope.launch(loader) { NativeBridge.nSeek(h, safe) } // seek also asks the OS to prefetch mapped pages
    }

    override fun setMonitor(on: Boolean) { handle.takeIf { it != 0L }?.let { NativeBridge.nSetMonitor(it, on) } }

    override fun setMetronome(on: Boolean, bpm: Int) {
        metronomeOn = on; this.bpm = bpm
        handle.takeIf { it != 0L }?.let { NativeBridge.nSetMetronome(it, on, bpm) }
    }

    override fun startRecording(outputDir: File, monitor: Boolean): Boolean {
        val h = handle.takeIf { it != 0L } ?: return false
        val f = File(outputDir, "take-${System.currentTimeMillis()}.wav")
        if (!NativeBridge.nStartRecord(h, f.absolutePath, monitor)) { f.delete(); return false }
        recFile = f
        _state.update { it.copy(recording = true, playing = false, positionSec = 0f) }
        startPoller()
        return true
    }

    override fun stopRecording(): RecordedTake {
        val h = handle.takeIf { it != 0L } ?: return RecordedTake(null, 0f)
        val dur = NativeBridge.nStopRecord(h)
        poller?.cancel()
        val f = recFile; recFile = null
        _state.update { it.copy(recording = false, playing = false, inputLevel = 0f, positionSec = 0f) }
        if (dur <= 0f || f == null) { f?.delete(); return RecordedTake(null, 0f) }
        return RecordedTake(f.absolutePath, dur)
    }

    private fun startPoller() {
        poller?.cancel()
        poller = scope.launch {
            while (isActive) {
                delay(33)
                val h = handle.takeIf { it != 0L } ?: break
                val running = NativeBridge.nIsRunning(h)
                val pos = NativeBridge.nPosition(h)
                val level = NativeBridge.nInputLevel(h)
                val reachedEnd = !running && _state.value.playing && !_state.value.recording
                _state.update { s ->
                    if (reachedEnd) s.copy(playing = false, positionSec = 0f, inputLevel = 0f)
                    else s.copy(positionSec = pos, inputLevel = if (s.recording) sqrt(level).coerceIn(0f, 1f) else 0f)
                }
                if (reachedEnd) scope.launch(loader) { if (handle == h) NativeBridge.nPause(h) }
                if (!running && !_state.value.recording) break
            }
        }
    }

    /** Sends changed effect settings for the supported effects. Queued on the loader thread, so it lands after the track's load. */
    private fun pushEffects(h: Long, t: com.dfox.onion.data.Track) {
        for (def in com.dfox.onion.data.EFFECTS) {
            val key = def.key
            if (key == "pitch") continue                       // baked offline, see resolveAudio
            val st = t.effects[key]
            val enabled = st?.enabled == true
            // Phone-first voicing: a given control value is more assertive than the web studio.
            // Keep the stored/UI value untouched; shape only the native DSP parameter to avoid slider feedback jumps.
            val rawAmount = (st?.amount ?: 50).coerceIn(0, 100) / 100.0
            val amount = (100.0 * Math.pow(rawAmount, .82) * 1.08).coerceIn(0.0, 100.0).toFloat()
            val rawMix = st?.mix
            val mix = if (rawMix == null) -1f else (100.0 * Math.sqrt(rawMix.coerceIn(0, 100) / 100.0) * 1.08).coerceIn(0.0, 100.0).toFloat()
            val preset = st?.preset ?: ""
            val sig = "$enabled|$amount|$mix|$preset"
            val k = "${t.id}|$key"
            if (fxSent[k] == sig || (st == null && fxSent[k] == null)) continue
            fxSent[k] = sig
            scope.launch(loader) { NativeBridge.nSetFx(h, t.id, key, enabled, amount, mix, preset) }
        }
    }

    // ---- offline-baked effects: pitch (auto-tune or semitone shift) and the speed part of the voice effects ----
    private sealed class Step {
        data class Tune(val key: String, val scale: String) : Step()
        data class Shift(val semitones: Float) : Step()
        data class Rate(val rate: Double) : Step()
    }

    private fun bakeSteps(project: Project, t: com.dfox.onion.data.Track): List<Step> {
        val steps = ArrayList<Step>()
        t.effects["pitch"]?.takeIf { it.enabled }?.let { pe ->
            if (pe.preset == "Natural") steps += Step.Tune(project.musicalKey.replace('♯', '#'), project.scale)
            else {
                val d = ((pe.amount - 50) / 50f).coerceIn(-1f, 1f)
                val st = sign(d) * d * d * 12f * 0.95f             // pitchSemitones(amount, strength 95) from the web build
                if (abs(st) >= 0.05f) steps += Step.Shift(st)
            }
        }
        var semis = 0f
        t.effects["voiceHigh"]?.takeIf { it.enabled }?.let { semis += 5f + 14f * it.amount.coerceIn(0, 100) / 100f }
        t.effects["voiceBaby"]?.takeIf { it.enabled }?.let { semis += 3f + 7f * it.amount.coerceIn(0, 100) / 100f }
        if (semis > 0f) steps += Step.Rate(2.0.pow(semis / 12.0))
        return steps
    }

    /** The file the native track should play: the original, or its baked version once that exists (the original keeps playing while it renders). */
    private fun resolveAudio(project: Project, t: com.dfox.onion.data.Track, source: String): String {
        val steps = bakeSteps(project, t)
        val src = File(source)
        if (steps.isEmpty() || !src.isFile) return source
        val tag = Integer.toHexString((steps.joinToString("|") + src.length() + src.lastModified()).hashCode())
        val dst = File(src.parentFile, "${src.name}.fx-$tag.wav")
        if (dst.isFile && dst.length() > 44) return dst.absolutePath
        if (baking[t.id] != dst.absolutePath) {
            baking[t.id] = dst.absolutePath
            scope.launch {
                val ok = withContext(Dispatchers.Default) { runSteps(src, dst, steps) }
                baking.remove(t.id)
                if (ok) {
                    src.parentFile?.listFiles { f -> f.name.startsWith("${src.name}.fx-") && f != dst }?.forEach { it.delete() }
                    lastProject?.let { update(it) }               // swap the baked audio in
                } else Log.e(TAG, "baking ${t.name} failed")
            }
        }
        return source
    }

    private fun runSteps(src: File, dst: File, steps: List<Step>): Boolean {
        var cur = src.absolutePath
        val temps = ArrayList<File>()
        try {
            for ((i, st) in steps.withIndex()) {
                val out = if (i == steps.lastIndex) dst else File(dst.path + ".s$i").also { temps += it }
                val ok = when (st) {
                    is Step.Tune -> NativeBridge.nVocal(cur, out.absolutePath, 1, st.key, st.scale, 95f, 6f, 0f, 0, 0, false)
                    is Step.Shift -> NativeBridge.nVocal(cur, out.absolutePath, 3, "", "", st.semitones, 0f, 0f, 0, 0, false)
                    is Step.Rate -> NativeBridge.nVocal(cur, out.absolutePath, 4, "", "", st.rate.toFloat(), 0f, 0f, 0, 0, false)
                }
                if (!ok) return false
                cur = out.absolutePath
            }
            return true
        } finally { temps.forEach { it.delete() } }
    }

    /** Offline mix rendering can be CPU- and disk-intensive; keep it off the UI thread. */
    override suspend fun exportMix(out: File): Float? {
        val h = handle.takeIf { it != 0L } ?: return null
        if (_state.value.recording) return null
        val seconds = withContext(loader) { NativeBridge.nExportMix(h, out.absolutePath) }
        return seconds.takeIf { it > 0f }
    }

    override suspend fun exportStem(trackId: String, out: File): Float? {
        val h = handle.takeIf { it != 0L } ?: return null
        if (_state.value.recording) return null
        val seconds = withContext(loader) { NativeBridge.nExportStem(h, trackId, out.absolutePath) }
        return seconds.takeIf { it > 0f }
    }

    override suspend fun calibrate(): Float? {
        val h = handle.takeIf { it != 0L } ?: return null
        if (_state.value.recording || _state.value.playing) return null
        val ms = withContext(loader) { NativeBridge.nCalibrate(h) }
        return ms.takeIf { it > 0f }
    }

    override fun setLatencyMs(ms: Float?) { handle.takeIf { it != 0L }?.let { NativeBridge.nSetLatencyMs(it, ms ?: -1f) } }

    override fun release() {
        val h = handle
        handle = 0
        scope.cancel()
        if (h != 0L) exec.execute { NativeBridge.nStop(h); NativeBridge.nDestroy(h); exec.shutdown() } else exec.shutdown()
    }
}
