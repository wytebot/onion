package com.dfox.onion.audio

import com.dfox.onion.data.TrackKind
import com.dfox.onion.data.RAW_VOCALS
import android.util.Log
import com.dfox.onion.data.EffectState
import com.dfox.onion.data.Project
import com.dfox.onion.data.effectiveVolume
import com.dfox.onion.data.audibleEffects
import com.dfox.onion.data.playbackFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sign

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
    private val loaded = java.util.concurrent.ConcurrentHashMap<String, String>()   // also cleared from the loader thread after a failed load
    private val loadFailures = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** trackId|effectKey -> last settings sent to the native chain (main thread only). */
    private val fxSent = HashMap<String, FxSig>()
    /** trackId -> the effects map last pushed. Live fader/fade drags copy the track but share this map, so an identity hit skips all 35 effects. */
    private val fxSeen = HashMap<String, Map<String, EffectState>>()
    /** Everything nUpdateTrack / nSetClipEdit / nSetAutomation carry. Compared by value, so a drag only sends what really moved. */
    private data class ParamSig(
        val volume: Float, val pan: Float, val muted: Boolean, val solo: Boolean, val offsetMs: Int,
        val trimStartMs: Int, val trimEndMs: Int, val fadeInMs: Int, val fadeOutMs: Int,
        val autoOn: Boolean, val autoStart: Float, val autoEnd: Float,
    )
    private data class FxSig(val enabled: Boolean, val amount: Float, val mix: Float, val preset: String)
    private fun paramSig(t: com.dfox.onion.data.Track) = ParamSig(t.effectiveVolume, t.pan, t.muted, t.solo, t.offsetMs, t.trimStartMs, t.trimEndMs, t.fadeInMs, t.fadeOutMs,
        t.automationEnabled, t.automationStartVolume, t.automationEndVolume)
    /** trackId -> last values sent to the native track (main thread only). */
    private val paramSent = HashMap<String, ParamSig>()
    /** Latest not-yet-delivered values per track. A busy loader thread (big load, bake) collects a drag's ticks here and applies only the newest. */
    private val paramPending = ConcurrentHashMap<String, ParamSig>()
    private val paramFlushQueued = AtomicBoolean(false)
    private var poller: Job? = null
    /** effect key -> last settings sent to the live monitor chain. */
    private val monFxSent = HashMap<String, FxSig>()
    @Volatile private var playQueued = false
    @Volatile private var transportGeneration = 0
    /** trackId -> derived file currently being rendered (pitch / voice effects bake the audio offline). */
    private val baking = HashMap<String, String>()
    private var lastProject: Project? = null
    private var recFile: File? = null
    private var metronomeOn = false
    private var bpm = 120

    companion object {
        /** Spectral denoise strength for new takes, 0..1. */
        private const val TAKE_DENOISE = 0.5f

        private const val TAG = "OboeAudioEngine"

        /** Native parameters for one effect. Live and offline renders both use this, so they shape values the same way. */
        class FxArgs(val enabled: Boolean, val amount: Float, val mix: Float, val preset: String)

        /**
         * Amount and Mix are boosted by [strong]. An unset Mix takes the value the FX page shows for it, boosted the same way.
         * This one function feeds the live monitor, playback and exports, so all three sound the same.
         */
        fun fxArgs(st: EffectState?, key: String? = null): FxArgs {
            val enabled = st?.enabled == true
            val amount = strong(st?.amount ?: 50)
            val mix = (st?.mix ?: SHOWN_MIX[key])?.let { strong(it) } ?: -1f
            return FxArgs(enabled, amount, mix, st?.preset ?: "")
        }

        /** Front-loaded slider response: a small move is clearly audible (10 -> 22, 25 -> 41, 50 -> 64); 0 and 100 are unchanged. */
        fun strong(v: Int): Float = (100.0 * Math.pow(v.coerceIn(0, 100) / 100.0, 0.65)).toFloat()

        /** Keep in step with DEFAULT_MIX in FxScreen.kt. */
        private val SHOWN_MIX = mapOf("bass" to 75, "saturation" to 22, "chorus" to 28, "echo" to 35, "reverb" to 14, "stereo" to 45, "spring" to 25)

        private fun bakedFile(src: File, steps: List<Step>): File {
            val tag = Integer.toHexString((steps.joinToString("|") + src.length() + src.lastModified()).hashCode())
            return File(src.parentFile, "${src.name}.fx-$tag.wav")
        }

        /**
         * Steps that bake pitch and voice effects into a derived file. All semitones are merged into one
         * time-preserving shift: the clip keeps its length, so the beat stays in sync, and each extra pass costs quality.
         */
        private val NAMED_SEMITONES = mapOf("Down 5 semitones" to -5f, "Down 1 octave" to -12f, "Up 5 semitones" to 5f, "Up 1 octave" to 12f)

        /** Total pitch shift in semitones. The live monitor and the offline render both use this. */
        fun shiftSemitones(fx: Map<String, EffectState>): Float {
            var semis = 0f
            fx["pitch"]?.takeIf { it.enabled && it.preset != "Natural" }?.let { pe ->
                // A FX-page chip picked before recording carries its exact interval in the preset name.
                val chip = pe.preset?.takeIf { it.startsWith("Shift ") }?.split(" ")?.getOrNull(1)?.toFloatOrNull()
                    ?.takeIf { pe.amount == shiftAmount(it) }
                val d = ((pe.amount - 50) / 50f).coerceIn(-1f, 1f)
                val named = NAMED_SEMITONES[pe.preset]?.takeIf { pe.amount == com.dfox.onion.data.PRESET_AMOUNT[pe.preset] }
                semis += chip ?: named ?: (sign(d) * d * d * 12f)
            }
            fx["voiceHigh"]?.takeIf { it.enabled }?.let { semis += 5f + 14f * it.amount.coerceIn(0, 100) / 100f }
            fx["voiceBaby"]?.takeIf { it.enabled }?.let { semis += 3f + 7f * it.amount.coerceIn(0, 100) / 100f }
            return semis
        }

        /** Slider amount that stands for a shift of [st] semitones. */
        fun shiftAmount(st: Float): Int = Math.round(50f + 50f * sign(st) * kotlin.math.sqrt((abs(st) / 12f).coerceAtMost(1f)))

        private fun bakeSteps(project: Project, t: com.dfox.onion.data.Track): List<Step> {
            val steps = ArrayList<Step>()
            if (t.audibleEffects["pitch"]?.let { it.enabled && it.preset == "Natural" } == true)
                steps += Step.Tune(project.musicalKey.replace('♯', '#'), project.scale)
            val semis = shiftSemitones(t.audibleEffects)
            if (abs(semis) >= 0.05f) steps += Step.Shift(semis)
            return steps
        }

        private val bakeLock = Any()

        /** Runs the steps in order through the native vocal tools. Blocking. Intermediate files are removed. */
        private fun runSteps(src: File, dst: File, steps: List<Step>): Boolean {
            var cur = src.absolutePath
            val temps = ArrayList<File>()
            try {
                for ((i, st) in steps.withIndex()) {
                    val out = if (i == steps.lastIndex) dst else File(dst.path + ".s$i").also { temps += it }
                    val ok = when (st) {
                        is Step.Tune -> NativeBridge.nVocal(cur, out.absolutePath, 1, st.key, st.scale, 95f, 6f, 0f, 0, 0, false)
                        is Step.Shift -> NativeBridge.nVocal(cur, out.absolutePath, 3, "", "", st.semitones, 0f, 0f, 0, 0, false)
                    }
                    if (!ok) return false
                    cur = out.absolutePath
                }
                return true
            } finally { temps.forEach { it.delete() } }
        }

        /**
         * Bakes [steps] from [src] into [dst] unless it already exists. Serialized, so the live and offline paths
         * never write the same temp files at once, and a bake already in progress is waited for rather than repeated.
         */
        private fun bake(src: File, dst: File, steps: List<Step>): Boolean = synchronized(bakeLock) {
            if (dst.isFile && dst.length() > 44) true else runSteps(src, dst, steps)
        }

        /**
         * The audio an offline render should use for [t]: the original, or its baked version. Blocks until the bake
         * is done (runs it now if the live engine hasn't started it), so an offline render never uses unbaked audio.
         * Returns null if the bake fails. Call off the main thread.
         */
        fun ensureBaked(project: Project, t: com.dfox.onion.data.Track, source: String): String? {
            val steps = bakeSteps(project, t)
            if (steps.isEmpty()) return source
            val src = File(source)
            if (!src.isFile) return null
            val dst = bakedFile(src, steps)
            return if (bake(src, dst, steps)) dst.absolutePath else null
        }

        /** Linear peak (0..1) to a meter position on a -60 dB .. 0 dB scale. */
        fun meterUnit(linear: Float): Float {
            val db = 20.0 * Math.log10(linear.toDouble().coerceAtLeast(1e-4))
            return ((db + 60.0) / 60.0).toFloat().coerceIn(0f, 1f)
        }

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
        val iter = loaded.keys.iterator()
        while (iter.hasNext()) {
            val gone = iter.next()
            if (project.tracks.any { t -> t.id == gone }) continue
            iter.remove()
            paramSent.remove(gone); paramPending.remove(gone); fxSeen.remove(gone)
            fxSent.keys.removeAll { k -> k.startsWith("$gone|") }
            exec.execute { NativeBridge.nRemoveTrack(h, gone) }   // same thread as loads, so order is kept
        }
        lastProject = project
        NativeBridge.nSetKeyBlend(h, KeyBlend.strength, KeyBlend.mask(project.musicalKey, project.scale))
        for (t in project.tracks) {
            val source = t.playbackFile ?: continue
            val file = resolveAudio(project, t, source)
            val sig = paramSig(t)
            if (loaded[t.id] == file) {
                if (paramSent[t.id] != sig) {                  // unchanged tracks cost nothing; a drag only touches the track being dragged
                    paramSent[t.id] = sig
                    paramPending[t.id] = sig
                    flushParams(h)
                }
            } else {
                loaded[t.id] = file
                paramSent[t.id] = sig; paramPending.remove(t.id)
                fxSeen.remove(t.id)
                fxSent.keys.removeAll { it.startsWith("${t.id}|") }
                scope.launch(loader) {
                    val ok = NativeBridge.nSetTrack(h, t.id, file, t.effectiveVolume, t.pan, t.muted, t.solo, t.offsetMs)
                    if (ok) { NativeBridge.nSetBalance(h, t.id, !RAW_VOCALS && t.kind == TrackKind.Vocal); NativeBridge.nSetStudioMic(h, t.id, !RAW_VOCALS && t.kind != TrackKind.Beat); NativeBridge.nSetAutoLevel(h, t.id, AutoLevel.targetDb(t.kind)); NativeBridge.nSetClipEdit(h, t.id, t.trimStartMs, t.trimEndMs, t.fadeInMs, t.fadeOutMs); NativeBridge.nSetAutomation(h, t.id, t.automationEnabled, t.automationStartVolume, t.automationEndVolume) }
                    if (!ok) {
                        Log.e(TAG, "failed to load ${t.name} from $file")
                        // Forget it so the next update tries again; before, one failed load (output still opening, file still being
                        // written) left the track silent for the whole session. Three tries, then stop so a bad file is not retried forever.
                        if ((loadFailures.merge(t.id, 1, Int::plus) ?: 1) < 3) loaded.remove(t.id, file)
                    }
                }
            }
            pushEffects(h, t)   // queued after the load/update above, so the native track exists when it runs
        }
    }

    /** One loader task drains every track's newest values, however many slider ticks arrived while the loader was busy. */
    private fun flushParams(h: Long) {
        if (!paramFlushQueued.compareAndSet(false, true)) return
        scope.launch(loader) {
            paramFlushQueued.set(false)                        // before draining: a tick that lands mid-drain queues another flush
            for (id in paramPending.keys.toList()) {
                val p = paramPending.remove(id) ?: continue
                NativeBridge.nUpdateTrack(h, id, p.volume, p.pan, p.muted, p.solo, p.offsetMs)
                NativeBridge.nSetClipEdit(h, id, p.trimStartMs, p.trimEndMs, p.fadeInMs, p.fadeOutMs)
                NativeBridge.nSetAutomation(h, id, p.autoOn, p.autoStart, p.autoEnd)
            }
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

    override fun setMonitorTune(strength: Float, scaleMask: Int) { handle.takeIf { it != 0L }?.let { NativeBridge.nSetMonitorTune(it, strength, scaleMask) } }
    override fun setMonitorVolume(v: Float) { handle.takeIf { it != 0L }?.let { NativeBridge.nSetMonitorVolume(it, v) } }
    override fun setSonicProfile(profile: Int, strength: Float) { handle.takeIf { it != 0L }?.let { NativeBridge.nSetSonicProfile(it, profile.coerceIn(0, 4), strength.coerceIn(0f, 1f)) } }
    override fun outputDeviceId(): Int = handle.takeIf { it != 0L }?.let { NativeBridge.nOutputDeviceId(it) } ?: 0

    override fun startMonitor(): Boolean {
        val h = handle.takeIf { it != 0L } ?: return false
        if (!NativeBridge.nStartMonitor(h)) return false
        _state.update { it.copy(monitoring = true) }
        startPoller()
        return true
    }

    override fun stopMonitor() {
        val h = handle.takeIf { it != 0L } ?: return
        NativeBridge.nStopMonitor(h)
        _state.update { it.copy(monitoring = false, inputLevel = if (it.recording) it.inputLevel else 0f) }
    }

    /** Pushes only the monitor effects that changed. Keys that vanished are switched off. Same shaping as a track's effects, so what is heard is what is recorded. */
    override fun setMonitorEffects(effects: Map<String, EffectState>) {
        val h = handle.takeIf { it != 0L } ?: return
        if (com.dfox.onion.data.RAW_VOCALS) return              // the monitor is the dry mic
        NativeBridge.nSetMonitorShift(h, shiftSemitones(effects))
        for (def in com.dfox.onion.data.EFFECTS) {
            val key = def.key
            if (key == "pitch") continue                       // handled by the monitor shifter above
            val fx = fxArgs(effects[key], key)
            val sig = FxSig(fx.enabled, fx.amount, fx.mix, fx.preset)
            if (monFxSent[key] == sig || (effects[key] == null && monFxSent[key] == null)) continue
            monFxSent[key] = sig
            NativeBridge.nSetMonitorFx(h, key, fx.enabled, fx.amount, fx.mix, fx.preset)
        }
    }

    override fun setMetronome(on: Boolean, bpm: Int) {
        metronomeOn = on; this.bpm = bpm
        handle.takeIf { it != 0L }?.let { NativeBridge.nSetMetronome(it, on, bpm) }
    }

    override fun startRecording(outputDir: File, monitor: Boolean, startSec: Float): Boolean {
        val h = handle.takeIf { it != 0L } ?: return false
        val f = File(outputDir, "take-${System.currentTimeMillis()}.wav")
        if (!NativeBridge.nStartRecord(h, f.absolutePath, monitor, startSec.coerceAtLeast(0f))) { f.delete(); return false }
        recFile = f
        _state.update { it.copy(recording = true, monitoring = false, playing = false, positionSec = startSec.coerceAtLeast(0f), inputLost = false) }
        startPoller()
        return true
    }

    override fun stopRecording(): RecordedTake {
        val h = handle.takeIf { it != 0L } ?: return RecordedTake(null, 0f)
        val dur = NativeBridge.nStopRecord(h)
        poller?.cancel()
        val f = recFile; recFile = null
        _state.update { it.copy(recording = false, playing = false, inputLevel = 0f, positionSec = 0f, inputLost = false) }
        if (dur <= 0f || f == null) { f?.delete(); return RecordedTake(null, 0f) }
        if (!RAW_VOCALS) cleanTake(f)
        return RecordedTake(f.absolutePath, dur)
    }

    /** Takes the steady mic hiss out of a finished take. Callers are already off the main thread. On any failure the take stays as recorded. */
    private fun cleanTake(f: File) {
        val tmp = File(f.parentFile, "${f.nameWithoutExtension}.clean.wav")
        val ok = runCatching { NativeBridge.nVocal(f.absolutePath, tmp.absolutePath, 6, "", "", TAKE_DENOISE, 0f, 0f, 0, 0, false) }.getOrDefault(false)
        if (!ok || !tmp.renameTo(f)) tmp.delete()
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
                val lost = _state.value.recording && NativeBridge.nInputLost(h)
                val mon = _state.value.monitoring && NativeBridge.nMonitorActive(h)   // false once the mic dropped or a take took over
                val reachedEnd = !running && _state.value.playing && !_state.value.recording
                _state.update { s ->
                    if (reachedEnd) s.copy(playing = false, positionSec = 0f, inputLevel = if (mon) meterUnit(level) else 0f, monitoring = mon)
                    else s.copy(positionSec = pos, inputLevel = if (s.recording || mon) meterUnit(level) else 0f, inputLost = s.recording && (s.inputLost || lost), monitoring = mon)
                }
                if (reachedEnd) scope.launch(loader) { if (handle == h) NativeBridge.nPause(h) }
                if (!running && !_state.value.recording && !_state.value.monitoring) break
            }
        }
    }

    /** Sends changed effect settings for the supported effects. Queued on the loader thread, so it lands after the track's load. */
    private fun pushEffects(h: Long, t: com.dfox.onion.data.Track) {
        val effects = t.audibleEffects
        val seen = fxSeen[t.id]
        if (seen === effects || seen == effects) return    // same map: nothing to diff (the common case while a fader or fade moves)
        fxSeen[t.id] = effects
        for (def in com.dfox.onion.data.EFFECTS) {
            val key = def.key
            if (key == "pitch") continue                       // baked offline, see resolveAudio
            val st = effects[key]
            if (seen != null && st == seen[key]) continue      // this effect didn't change since the last full push
            val fx = fxArgs(st, key)
            val sig = FxSig(fx.enabled, fx.amount, fx.mix, fx.preset)
            val k = "${t.id}|$key"
            if (fxSent[k] == sig || (st == null && fxSent[k] == null)) continue
            fxSent[k] = sig
            scope.launch(loader) { NativeBridge.nSetFx(h, t.id, key, fx.enabled, fx.amount, fx.mix, fx.preset) }
        }
    }

    // ---- offline-baked effects: pitch (auto-tune or semitone shift) and the speed part of the voice effects ----
    private sealed class Step {
        data class Tune(val key: String, val scale: String) : Step()
        data class Shift(val semitones: Float) : Step()
    }

    /** The file the native track should play: the original, or its baked version once that exists (the original keeps playing while it renders). */
    private fun resolveAudio(project: Project, t: com.dfox.onion.data.Track, source: String): String {
        val steps = bakeSteps(project, t)
        val src = File(source)
        if (steps.isEmpty() || !src.isFile) return source
        val dst = bakedFile(src, steps)
        if (dst.isFile && dst.length() > 44) return dst.absolutePath
        if (baking[t.id] != dst.absolutePath) {
            baking[t.id] = dst.absolutePath
            scope.launch {
                val ok = withContext(Dispatchers.Default) { bake(src, dst, steps) }
                baking.remove(t.id)
                if (ok) {
                    src.parentFile?.listFiles { f -> f.name.startsWith("${src.name}.fx-") && f != dst }?.forEach { it.delete() }
                    lastProject?.let { update(it) }               // swap the baked audio in
                } else Log.e(TAG, "baking ${t.name} failed")
            }
        }
        return source
    }

    override suspend fun calibrate(): Float? {
        val h = handle.takeIf { it != 0L } ?: return null
        if (_state.value.recording || _state.value.playing) return null
        val ms = withContext(loader) { NativeBridge.nCalibrate(h) }
        return ms.takeIf { it > 0f }
    }

    /** Output sample rate of the open native engine, or 0 if there isn't one. */
    fun sampleRate(): Int = handle.takeIf { it != 0L }?.let { NativeBridge.nSampleRate(it) } ?: 0

    override fun setLatencyMs(ms: Float?) { handle.takeIf { it != 0L }?.let { NativeBridge.nSetLatencyMs(it, ms ?: -1f) } }

    override fun setRouteLatencyMs(ms: Float) { handle.takeIf { it != 0L }?.let { NativeBridge.nSetRouteLatencyMs(it, ms.coerceIn(0f, 600f)) } }

    override fun release() {
        val h = handle
        handle = 0
        scope.cancel()
        if (h != 0L) exec.execute { NativeBridge.nStop(h); NativeBridge.nDestroy(h); exec.shutdown() } else exec.shutdown()
    }
}
