package com.dfox.onion

import android.app.Application
import com.dfox.onion.account.BillingApi
import com.dfox.onion.account.EntitlementCache
import com.dfox.onion.account.AuthRepo
import android.app.Activity
import com.dfox.onion.audio.AacEncoder
import com.dfox.onion.audio.AudioHost
import com.dfox.onion.audio.OfflineRenderer
import com.dfox.onion.audio.Mp3Encoder
import com.dfox.onion.export.*
import com.dfox.onion.recovery.CrashGuard
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.dfox.onion.audio.PreviewPlayer
import com.dfox.onion.audio.RenderedPreview
import com.dfox.onion.audio.renderKey
import com.dfox.onion.audio.KeyBlend
import com.dfox.onion.audio.mixMime
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.dfox.onion.audio.Headphones
import com.dfox.onion.audio.NativeBridge
import com.dfox.onion.audio.StudioAudioSession
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.dfox.onion.audio.AudioEngine
import com.dfox.onion.audio.AudioImporter
import com.dfox.onion.audio.OboeAudioEngine
import com.dfox.onion.audio.EngineState
import com.dfox.onion.audio.StubAudioEngine
import com.dfox.onion.audio.SwitchingAudioEngine
import com.dfox.onion.data.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** Auto Tune strength 0..100 and pitch shift in semitones on a track, with the chip names the dock shows for them. */
data class VoiceUi(val tune: Int = 0, val shift: Int = 0, val tuneLabel: String? = null, val shiftLabel: String? = null)

/** The voice stage of the track's saved render pipeline (nothing when the audio was replaced since). */
fun Track.voiceUi(): VoiceUi = validRender()?.let { VoiceUi(it.tune, it.shift, it.tuneLabel, it.shiftLabel) } ?: VoiceUi()

data class UiState(
    val loaded: Boolean = false,
    val projects: List<Project> = emptyList(),
    val query: String = "",
    val selectedTrackId: String? = null,
    val armedTrackId: String? = null,
    val message: String? = null,
    val signInError: String? = null,
    val hapticsOn: Boolean = true,
    val metronomeOn: Boolean = false,
    val monitorOn: Boolean = false,
    /** Auto Tune 0..100 for the live monitor and the next take. */
    val liveTune: Int = 0,
    val keyBlend: Boolean = false,
    /** Live monitor level, linear gain (1.0 = 0 dB gain). */
    val monitorVolume: Float = 1f,
    /** The FX page's own live volume. It is added (in dB) to [monitorVolume], the Studio one. */
    val monitorFxVolume: Float = 1f,
    /** Signed-in Google account (milestone 3). Null = signed out. */
    val userEmail: String? = null,
    val proPlan: PlanId? = null,
    /** False until the plan is known: from the cache, a server check (even one that failed), or signing out. Limits are not judged before then. */
    val planKnown: Boolean = false,
    /** Measured mic round trip in ms (null = automatic estimate). */
    val latencyMs: Float? = null,
    val calibrating: Boolean = false,
    val exporting: Boolean = false,
    val proExpiresAt: Long = 0L,
    val usdNgnRate: Double = 1500.0,
    val accountBusy: Boolean = false,
    val billingPending: Boolean = false,
    val billingTransactions: List<BillingApi.Transaction> = emptyList(),
    val billingHistoryAvailable: Boolean = false,
    /** Progress text while a vocal job (polish, choir) runs, else null. */
    /** The Auto tool being rendered right now, so the card and the dock show it before the render finishes. */
    val pendingAuto: PendingAuto? = null,
    /** Desired Auto Tool states queued while another offline vocal render is finishing. */
    val pendingAutos: List<PendingAuto> = emptyList(),
    val vocalBusy: String? = null,
    /** 0..1 while the running vocal job can report it; null = indeterminate. */
    val vocalProgress: Float? = null,
    /** Rendered preview: the offline render is being made, or it is playing. */
    val previewRendering: Boolean = false,
    val previewPlaying: Boolean = false,
    /** Export queue as the app sees it; [exporting] is true while any job is queued or rendering. */
    val exportJobs: List<ExportJob> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** Blocking "working…" popup (adding a beat, exporting). Null = hidden. */
    val processing: String? = null,
    val processingDetail: String? = null,
    /** True when the work keeps going without the popup (an export), so the popup may offer "Continue in background". */
    val processingBackgroundable: Boolean = false,
    /** The export-result page is playing the finished file. */
    val resultPlaying: Boolean = false,
)

/** Auto Clean's key-aware tuning step. Strength is on autoTune's 0..100 scale (native divides by 100). */
private const val AUTO_CLEAN_TUNE_STRENGTH = 88
private const val AUTO_CLEAN_RETUNE_MS = 18
/** Higher strength snaps faster: 2 ms is the hard, obvious Auto Tune sound. */
private fun retuneMs(strength: Int): Float = (18f * (1f - OboeAudioEngine.strong(strength) / 100f)).coerceAtLeast(2f)

/** Outlives any ViewModel: the last unsaved edits are written from here when a ViewModel is cleared (see onCleared). */
private val flushScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

data class PendingAuto(val trackId: String, val key: String, val strength: Int)

class OnionViewModel(app: Application) : AndroidViewModel(app) {
    private val store = ProjectStore(app)
    /** Oboe opens on Dispatchers.IO; the proxy keeps startup from blocking the first screen. */
    val engine: SwitchingAudioEngine = AudioHost.engine
    private var openId: String? = null
    private val saveJobs = HashMap<String, Job>()
    /** projectId -> version of the newest edit not yet confirmed written. onCleared saves exactly these, not every project. */
    private val dirty = HashMap<String, Long>()
    private var dirtyCounter = 0L
    private val undoStacks = HashMap<String, ArrayDeque<Project>>()
    private val redoStacks = HashMap<String, ArrayDeque<Project>>()
    val engineState: StateFlow<EngineState> = engine.state

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui

    private val prefs = app.getSharedPreferences("onion_prefs", Context.MODE_PRIVATE)

    /**
     * Studio resume. The project open in the studio is remembered in prefs ([markStudio]); if the process dies (Android reclaiming memory,
     * a crash, swiping the app away) the next launch offers it back once ([resumeOffer]). Yes opens it, No discards it.
     * While an offer is unanswered the marker is left alone, so closing the app again still offers it next time.
     */
    private val resumeCandidate: String? = prefs.getString("studio_project", null)
    private var resumePending = resumeCandidate != null
    private val _resumeOffer = MutableStateFlow<String?>(null)
    val resumeOffer: StateFlow<String?> = _resumeOffer

    /** Called by the app shell as the user moves: a project id while they are in its studio screens, null once they are back at the library. */
    fun markStudio(id: String?) {
        if (resumePending) return
        prefs.edit().apply { if (id == null) remove("studio_project") else putString("studio_project", id) }.apply()
    }

    /** Yes: returns the project id to open in the studio. */
    fun acceptResume(): String? {
        val id = _resumeOffer.value ?: return null
        _resumeOffer.value = null
        resumePending = false
        openProject(id)
        return id
    }

    /** No: the project is discarded. */
    fun declineResume() {
        val id = _resumeOffer.value ?: return
        _resumeOffer.value = null
        resumePending = false
        prefs.edit().remove("studio_project").apply()
        delete(id)
    }
    private val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val deviceCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { enforceMonitorRoute(); applySonicRoute() }
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { enforceMonitorRoute(); applySonicRoute() }

        /** Monitoring must stay on a wired/USB route: unplugging, or Bluetooth taking over, turns it off at once. */
        private fun enforceMonitorRoute() {
            if (!_ui.value.monitorOn) return
            val why = Headphones.monitorBlockReason(audioManager) ?: return
            turnMonitorOff("Input monitoring turned off. " + why)
        }
    }

    // ---------- audio focus, unplug and lost-microphone handling (item 9) ----------
    private var recordingPid: String? = null
    private var resumeAfterFocus = false
    private val session = StudioAudioSession(app, object : StudioAudioSession.Listener {
        override fun onFocusLost(transient: Boolean) {
            if (interruptRecording("Another app took the audio")) return
            if (engine.state.value.monitoring) { turnMonitorOff("Another app took the audio — live monitor turned off"); return }
            if (engine.state.value.playing) {
                resumeAfterFocus = transient      // set first: pausing makes the state collector run, and it must keep focus for a transient loss
                engine.pause()                    // (a call or assistant: carry on when it ends; a permanent loss stays paused)
                notify(if (transient) "Playback paused — another app is using the audio" else "Playback stopped — another app took the audio")
            }
        }
        override fun onFocusGained() {
            if (resumeAfterFocus && !engine.state.value.playing && !engine.state.value.recording) engine.play()
            resumeAfterFocus = false
        }
        override fun onBecomingNoisy() {
            resumeAfterFocus = false
            if (interruptRecording("Headphones disconnected — recording stopped")) return
            if (engine.state.value.monitoring) { turnMonitorOff("Headphones disconnected — live monitor turned off"); return }
            if (engine.state.value.playing) { engine.pause(); notify("Headphones disconnected — playback paused") }
        }
    })

    /** Ends a take that focus loss or an unplug has made unusable. Returns true if a recording was running or starting. */
    private fun interruptRecording(why: String): Boolean {
        if (startingRecording) { cancelRecordStart = true; notify(why); return true }
        if (!engine.state.value.recording) return false
        stopAndCommitRecording(recordingPid ?: openId ?: return true, why)
        return true
    }

    /** If playback never actually started (nothing to play, say), don't keep other apps' audio paused. */
    private fun releaseFocusIfIdleSoon() {
        viewModelScope.launch {
            delay(1500)
            val s = engine.state.value
            if (!s.playing && !s.recording && !resumeAfterFocus && !startingRecording) session.release()
        }
    }

    /** Takes focus before audio starts, so a call in progress refuses it without a blip of sound. */
    private fun focusOrNotify(): Boolean {
        if (session.acquire()) return true
        notify("Can't start — another app (a call, for example) is using the audio")
        return false
    }

    private val auth = AuthRepo(app)
    private val billing = BillingApi(auth)
    private val proCache = EntitlementCache(app)
    private var paymentConfirmJob: Job? = null

    init {
        AudioHost.start()
        viewModelScope.launch {
            AudioHost.awaitReady()
            if (!AudioHost.nativeOk) notify("Native audio could not start on this device")
        }
        viewModelScope.launch {
            // Hold focus while the studio plays or records; give it back when idle (unless waiting to resume after a call).
            engine.state.map { it.playing || it.recording || it.monitoring }.distinctUntilChanged().collect { active ->
                if (active) {
                    resumeAfterFocus = false
                    if (!session.acquire()) {
                        if (!interruptRecording("Another app is using the audio")) { engine.pause(); notify("Playback stopped — another app is using the audio") }
                    }
                } else if (!resumeAfterFocus) session.release()
            }
        }
        viewModelScope.launch {
            // The mic stream dropped (Bluetooth/USB unplug, call): the take is already finalised natively; collect and save it.
            engine.state.collect { s ->
                if (s.recording && s.inputLost) stopAndCommitRecording(recordingPid ?: openId ?: return@collect, "Microphone disconnected")
            }
        }
        viewModelScope.launch {
            // The monitor stopped by itself (mic unplugged, app went to the background): the switch follows.
            var was = false
            engine.state.map { it.monitoring }.distinctUntilChanged().collect { on ->
                if (was && !on && _ui.value.monitorOn && !engine.state.value.recording && !startingRecording && !stoppingRecording) turnMonitorOff("Live monitor turned off")
                was = on
            }
        }
        viewModelScope.launch {
            // The live monitor plays the effects of the layer the next take goes to.
            _ui.map { s -> liveFxTrack(openId?.let { id -> s.projects.firstOrNull { it.id == id } }, s)?.effects.orEmpty() }
                .distinctUntilChanged().collect { engine.setMonitorEffects(it) }
        }
        viewModelScope.launch {
            _ui.map { s ->
                val p = openId?.let { id -> s.projects.firstOrNull { it.id == id } }
                listOf(s.liveTune, p?.musicalKey.orEmpty(), p?.scale.orEmpty())
            }.distinctUntilChanged().collect { (tune, key, scale) ->
                val t = tune as Int
                // No background blend here: the tuner delays the voice a few ms, heard as an echo against your own. Only Auto Tune, chosen by the user, tunes the monitor.
                engine.setMonitorTune(if (t > 0) OboeAudioEngine.strong(t) / 100f else 0f, scaleMask(key as String, scale as String))
            }
        }
        KeyBlend.enabled = prefs.getBoolean("key_blend", false)
        _ui.update { it.copy(keyBlend = KeyBlend.enabled) }
        // A new beat in the open project sets the project key, once, so the blend follows the music.
        viewModelScope.launch {
            _ui.map { s -> openId?.let { id -> s.projects.firstOrNull { it.id == id } }?.let { p -> p.id to p.tracks.firstOrNull { it.kind == TrackKind.Beat }?.playbackFile } }
                .distinctUntilChanged().collect { pair ->
                    val pid = pair?.first ?: return@collect
                    val beat = pair.second ?: return@collect
                    if (prefs.getString("key_for_$pid", null) == beat) return@collect
                    val found = withContext(Dispatchers.IO) { runCatching { NativeBridge.nDetectKey(beat) }.getOrDefault(-1) }
                    prefs.edit().putString("key_for_$pid", beat).apply()
                    if (found < 0) { notify("Couldn't tell the beat's key. Set it in Studio Settings"); return@collect }
                    val key = KeyBlend.NOTES[found % 12]; val scale = if (found >= 12) "Minor" else "Major"
                    edit(pid) { it.copy(musicalKey = key, scale = scale) }
                    notify("Key set to $key $scale from the beat")
                }
        }
        ExportHub.init(app)
        CrashGuard.install(app) { _ui.value.projects }
        viewModelScope.launch { ExportHub.jobs.collect { onExportJobs(it) } }
        resumeQueuedExportsInForeground(app)   // anything interrupted by the last shutdown
        if (auth.signedIn) {
            _ui.update { it.copy(userEmail = auth.email) }
            proCache.read()?.let { cached ->
                _ui.update { it.copy(usdNgnRate = cached.usdNgnRate) }
                applyPro(cached.expiresAt, cached.plan)
            }
            refreshPro()
        } else markPlanKnown()
        audioManager.registerAudioDeviceCallback(deviceCb, Handler(Looper.getMainLooper()))
        applySonicRoute()
        setMonitorFxVolume(prefs.getFloat("monitor_fx_volume", 1f))
        setMonitorVolume(prefs.getFloat("monitor_volume", 1f))
        if (prefs.contains("latency_ms")) {
            val ms = prefs.getFloat("latency_ms", -1f).takeIf { it >= 0f }
            _ui.update { it.copy(latencyMs = ms) }
            engine.setLatencyMs(ms)
        }
        viewModelScope.launch {
            val list = store.loadAll()
            _ui.update { it.copy(projects = list, loaded = true) }
            if (resumeCandidate != null) {
                if (list.any { it.id == resumeCandidate }) _resumeOffer.value = resumeCandidate
                else { resumePending = false; prefs.edit().remove("studio_project").apply() }   // the project is gone; nothing to offer
            }
            if (CrashGuard.consumeCrashNotice(getApplication())) notify("Onion closed unexpectedly last time. Your projects were saved.")
            onExportJobs(ExportHub.jobs.value)
        }
    }

    /** 0=Auto, 1=phone speaker, 2=earpiece, 3=headphones, 4=external speaker. */
    val sonicOutputMode: Int get() = prefs.getInt("sonic_output_mode", 0)
    fun setSonicOutputMode(mode: Int) { prefs.edit().putInt("sonic_output_mode", mode.coerceIn(0,4)).apply(); applySonicRoute() }
    private fun applySonicRoute() {
        val selected = sonicOutputMode
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val routedId = engine.outputDeviceId()
        val routed = outputs.firstOrNull { routedId != 0 && it.id == routedId }
        val device = routed ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val resolved = if (selected != 0) selected else when {
            device?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> 2
            device?.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || device?.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || device?.type == AudioDeviceInfo.TYPE_USB_HEADSET || device?.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || device?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> if (device.productName.toString().contains("speaker", true)) 4 else 3
            device?.type == AudioDeviceInfo.TYPE_BLE_SPEAKER || device?.type == AudioDeviceInfo.TYPE_USB_DEVICE || device?.type == AudioDeviceInfo.TYPE_AUX_LINE -> 4
            else -> 1
        }
        // The automatic output EQ and level rider stay off: only effects the singer picks colour the voice.
        engine.setSonicProfile(0, 0f)
    }

    fun project(id: String?): Project? = _ui.value.projects.firstOrNull { it.id == id }
    fun notify(msg: String?) = _ui.update { it.copy(message = msg) }
    fun clearSignInError() = _ui.update { it.copy(signInError = null) }
    /** Routine success confirmations (undo, apply, save, sign-in…) stay silent: the UI already shows the result.
     *  Only errors, blockers and payment/export outcomes go through [notify] and appear as a toast. */
    @Suppress("UNUSED_PARAMETER")
    fun ack(msg: String) = Unit

    // ---------- processing popup ----------
    /** Export job whose progress the popup is following; cleared when it finishes, fails, is removed or the user hides the popup. */
    private var watchedExportJob: String? = null
    private fun showProcessing(title: String, detail: String? = null, backgroundable: Boolean = false) =
        _ui.update { it.copy(processing = title, processingDetail = detail, processingBackgroundable = backgroundable) }
    private fun hideProcessing() {
        watchedExportJob = null
        _ui.update { if (it.processing == null) it else it.copy(processing = null, processingDetail = null, processingBackgroundable = false) }
    }
    /** "Continue in background": hides the popup; the export itself keeps running in its service. */
    fun dismissProcessing() = hideProcessing()
    fun setQuery(q: String) = _ui.update { it.copy(query = q) }
    fun toggleHaptics() = _ui.update { it.copy(hapticsOn = !it.hapticsOn) }
    fun toggleMonitor() {
        val turnOn = !_ui.value.monitorOn
        if (turnOn) Headphones.monitorBlockReason(audioManager)?.let { notify(it); return }
        if (turnOn && ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            notify("Microphone permission is needed for live monitoring. Allow it in Android settings and try again")
            return
        }
        _ui.update { it.copy(monitorOn = turnOn) }
        engine.setMonitor(turnOn)
        syncMonitor()
    }

    // ---------- live monitor (hear your effects before you record) ----------
    fun setMonitorVolume(v: Float) {
        val safe = VolumeScale.clamp(v)
        prefs.edit().putFloat("monitor_volume", safe).apply()
        _ui.update { it.copy(monitorVolume = safe) }
        applyMonitorVolume()
    }
    fun setMonitorFxVolume(v: Float) {
        val safe = VolumeScale.clamp(v)
        prefs.edit().putFloat("monitor_fx_volume", safe).apply()
        _ui.update { it.copy(monitorFxVolume = safe) }
        applyMonitorVolume()
    }
    private fun applyMonitorVolume() = engine.setMonitorVolume(VolumeScale.effective(_ui.value.monitorVolume, _ui.value.monitorFxVolume))
    private val monitorLock = Mutex()
    /** Makes the microphone match the Monitor switch. While a take runs the take's own input feeds the monitor, so nothing opens here. Serialised, off the main thread. */
    private fun syncMonitor() {
        viewModelScope.launch(Dispatchers.IO) {
            monitorLock.withLock {
                if (engine.state.value.recording || startingRecording) return@withLock
                val want = _ui.value.monitorOn
                if (want && !engine.state.value.monitoring) {
                    if (!focusOrNotify()) { _ui.update { it.copy(monitorOn = false) }; engine.setMonitor(false); return@withLock }
                    if (!engine.startMonitor()) {
                        _ui.update { it.copy(monitorOn = false) }
                        engine.setMonitor(false)
                        notify("Couldn't open the microphone for monitoring")
                    }
                } else if (!want && engine.state.value.monitoring) engine.stopMonitor()
            }
        }
    }
    private fun turnMonitorOff(why: String?) {
        if (_ui.value.monitorOn) _ui.update { it.copy(monitorOn = false) }
        engine.setMonitor(false)
        syncMonitor()
        why?.let { notify(it) }
    }

    private fun scaleMask(key: String, scale: String): Int = KeyBlend.mask(key, scale)

    /** The layer whose effects the live monitor plays and the next take keeps: the armed layer, else the selected vocal, else the first vocal. */
    private fun liveFxTrack(p: Project?, s: UiState): Track? {
        val tracks = p?.tracks ?: return null
        return tracks.firstOrNull { it.id == s.armedTrackId && it.kind != TrackKind.Beat }
            ?: tracks.firstOrNull { it.id == s.selectedTrackId && it.kind != TrackKind.Beat }
            ?: tracks.firstOrNull { it.kind != TrackKind.Beat }
    }

    /** Plays a few clicks through the speaker and times how long they take to come back through the mic. */
    fun calibrateMic() {
        val s = _ui.value
        if (s.calibrating) return
        if (engine.state.value.recording || engine.state.value.playing) { notify("Stop playback first"); return }
        if (Headphones.connected(audioManager)) { notify("Disconnect headphones (wired or Bluetooth) — the phone's mic has to hear its own speaker"); return }
        _ui.update { it.copy(calibrating = true) }
        viewModelScope.launch {
            val ms = engine.calibrate()
            _ui.update { it.copy(calibrating = false, latencyMs = ms ?: it.latencyMs) }
            if (ms == null) notify("Couldn't hear the clicks. Raise the volume, hold the speaker near the mic and try again in a quiet room")
            else {
                engine.setLatencyMs(ms)
                prefs.edit().putFloat("latency_ms", ms).apply()
                ack("Mic timing set: ${ms.toInt()} ms")
            }
        }
    }
    fun resetCalibration() {
        prefs.edit().remove("latency_ms").apply()
        _ui.update { it.copy(latencyMs = null) }
        engine.setLatencyMs(null)
        ack("Mic timing back to automatic")
    }
    fun toggleMetronome() {
        _ui.update { it.copy(metronomeOn = !it.metronomeOn) }
        engine.setMetronome(_ui.value.metronomeOn, project(openId)?.bpm ?: 120)
    }
    fun selectTrack(id: String?) = _ui.update { it.copy(selectedTrackId = id) }
    fun seekTo(seconds: Float) { engine.seek(seconds.coerceAtLeast(0f)) }

    // ---------- projects ----------
    /** [touch] = true moves the project to the top of the library (new/changed content); false keeps its place (slider drags, settings). */
    private fun commit(p: Project, touch: Boolean = true, recordHistory: Boolean = true) {
        val previous = project(p.id)
        if (recordHistory && previous != null && previous != p) {
            val stack = undoStacks.getOrPut(p.id) { ArrayDeque() }
            stack.addLast(previous)
            while (stack.size > 60) stack.removeFirst()
            redoStacks.getOrPut(p.id) { ArrayDeque() }.clear()
        }
        val stamped = if (touch) p.copy(updated = System.currentTimeMillis()) else p
        val updated = stamped.reconciledPremium()   // drops Pro rows whose track/effect/take dependency is gone
        _ui.update { s ->
            if (touch || s.projects.none { it.id == p.id }) s.copy(projects = listOf(updated) + s.projects.filterNot { it.id == p.id })
            else s.copy(projects = s.projects.map { if (it.id == p.id) updated else it })
        }
        refreshHistoryState(p.id)
        if (updated.id == openId) engine.update(updated)
        // Debounced: a slider drag fires dozens of edits a second; write the latest one shortly after it settles.
        saveJobs[updated.id]?.cancel()
        val version = ++dirtyCounter
        dirty[updated.id] = version
        saveJobs[updated.id] = viewModelScope.launch {
            delay(250)
            try {
                store.save(project(updated.id) ?: updated)
                if (dirty[updated.id] == version) dirty.remove(updated.id)   // a newer edit during the write keeps its own mark
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Still marked dirty, so the next edit or the next close saves it again.
                notify(SAVE_FAILED_MESSAGE)
            }
        }
    }
    /** Edits a project in place (see [commit] for [touch]). */
    private fun edit(id: String, touch: Boolean = false, f: (Project) -> Project) { project(id)?.let { commit(f(it), touch) } }


    private fun refreshHistoryState(pid: String) {
        _ui.update { it.copy(canUndo = undoStacks[pid]?.isNotEmpty() == true, canRedo = redoStacks[pid]?.isNotEmpty() == true) }
    }
    fun undo(pid: String) {
        val stack = undoStacks[pid] ?: return
        if (stack.isEmpty()) return
        val current = project(pid) ?: return
        redoStacks.getOrPut(pid) { ArrayDeque() }.addLast(current)
        commit(stack.removeLast(), touch = false, recordHistory = false)
        refreshHistoryState(pid)
        ack("Undo")
    }
    fun redo(pid: String) {
        val stack = redoStacks[pid] ?: return
        if (stack.isEmpty()) return
        val current = project(pid) ?: return
        undoStacks.getOrPut(pid) { ArrayDeque() }.addLast(current)
        commit(stack.removeLast(), touch = false, recordHistory = false)
        refreshHistoryState(pid)
        ack("Redo")
    }

    fun newProject(): String {
        val n = _ui.value.projects.size + 1
        val p = Project(name = "Untitled $n")
        commit(p); return p.id
    }
    fun rename(id: String, name: String) = edit(id) { it.copy(name = name.trim().take(128).ifEmpty { it.name }) }
    fun duplicate(id: String) {
        val src = project(id) ?: return
        val copy = src.copy(id = uid(), name = "${src.name} copy", finished = false, mixFile = null)
        viewModelScope.launch {
            try {
                commit(store.withOwnAudio(copy, src.id))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                notify("Couldn't duplicate the project: check free storage")
            }
        }
    }
    fun delete(id: String) {
        saveJobs.remove(id)?.cancel()
        dirty.remove(id)
        undoStacks.remove(id); redoStacks.remove(id)
        // Queued exports of this project would only fail later ("no longer on the device"); a render already running can't be stopped.
        ExportHub.jobs.value.filter { it.projectId == id && it.state == com.dfox.onion.export.JobState.Queued }.forEach { ExportHub.cancelQueued(it.id) }
        if (openId == id) {
            openId = null
            resumeAfterFocus = false
            if (_ui.value.previewPlaying) stopPreview()
            // Playback stops now. A take in progress is finalised and discarded (commitTake drops takes for a project that is gone).
            if (startingRecording) cancelRecordStart = true
            else if (engine.state.value.recording) stopAndCommitRecording(id, null)
            else engine.stop()
            _ui.update { it.copy(selectedTrackId = null, armedTrackId = null) }
        }
        _ui.update { s -> s.copy(projects = s.projects.filterNot { it.id == id }) }
        viewModelScope.launch {
            // Wait (bounded) for a recording to finish writing so its file isn't recreated inside the folder being deleted.
            var waited = 0
            while ((startingRecording || stoppingRecording || engine.state.value.recording) && waited < 60) { delay(50); waited++ }
            store.delete(id)
        }
    }
    fun setFinished(id: String, v: Boolean) = edit(id) { it.copy(finished = v) }
    fun setBpm(id: String, bpm: Int) = edit(id) { it.copy(bpm = bpm.coerceIn(40, 240)) }
    fun setKey(id: String, key: String, scale: String) {
        // A key chosen by hand is kept until the beat changes.
        project(id)?.tracks?.firstOrNull { it.kind == TrackKind.Beat }?.playbackFile?.let { prefs.edit().putString("key_for_$id", it).apply() }
        edit(id) { it.copy(musicalKey = key, scale = scale) }
    }
    fun setKeyBlend(on: Boolean) {
        KeyBlend.enabled = on
        prefs.edit().putBoolean("key_blend", on).apply()
        _ui.update { it.copy(keyBlend = on) }
        openId?.let { project(it) }?.let { engine.update(it) }
    }
    fun setLyrics(id: String, text: String) = edit(id) { it.copy(lyrics = text) }
    fun openProject(id: String) { openId = id; refreshHistoryState(id); project(id)?.let { engine.load(it) }; collectOrphanAudio(id); _ui.update { it.copy(selectedTrackId = it.selectedTrackId.takeIf { sel -> project(id)?.tracks?.any { t -> t.id == sel } == true }) } }

    /**
     * Deletes audio in the project's folder that neither the project nor its undo/redo history uses (replaced takes, undone polish
     * results, cancelled jobs, stale bake/resample caches). Skipped while recording or processing; recent files are always kept.
     */
    private fun collectOrphanAudio(pid: String) {
        viewModelScope.launch {
            delay(3000)   // let the studio open first
            if (openId != pid || engine.state.value.recording || startingRecording || stoppingRecording || _ui.value.vocalBusy != null) return@launch
            val history = listOfNotNull(project(pid)) + undoStacks[pid].orEmpty() + redoStacks[pid].orEmpty()
            runCatching { store.collectOrphans(pid, history) }
        }
    }

    // ---------- tracks ----------
    private fun editTrack(pid: String, tid: String, f: (Track) -> Track) =
        edit(pid) { p -> p.copy(tracks = p.tracks.map { if (it.id == tid) f(it) else it }) }

    /** Applies [f] to every clip in the lane that [tid] belongs to (lane-level settings and audio). */
    private fun editLane(pid: String, tid: String, f: (Track) -> Track) =
        edit(pid) { p ->
            val lane = p.tracks.firstOrNull { it.id == tid }?.lane ?: return@edit p
            p.copy(tracks = p.tracks.map { if (it.lane == lane) f(it) else it })
        }

    private fun isProPlan(): Boolean = _ui.value.proPlan != null

    /** Android refuses a foreground-service start from the background, so queued exports resume only once the app is visible. */
    private fun resumeQueuedExportsInForeground(app: Application) {
        if (!ExportHub.hasQueued()) return
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { ExportService.start(app); return }
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event != Lifecycle.Event.ON_START) return
                source.lifecycle.removeObserver(this)
                if (ExportHub.hasQueued()) ExportService.start(app)
            }
        })
    }

    /** Set once the plan is known, so a Pro user is never judged on the Free limits while the server answer is pending. */
    private fun markPlanKnown() = _ui.update { it.copy(planKnown = true) }

    /**
     * Null when a track of [kind] may be added. While the plan is still being checked every add is refused with a
     * "checking" message (retry in a moment); after that the plan's limits apply.
     */
    private fun addGate(tracks: List<Track>, kind: TrackKind): String? =
        com.dfox.onion.data.trackGate(_ui.value.planKnown, tracks, kind, isProPlan())

    /** The layer a finished take lands on: the armed layer, else the selected empty one. Null means a new layer is needed. */
    private fun takeTarget(pid: String): Track? {
        val p = project(pid) ?: return null
        val armed = _ui.value.armedTrackId
        val sel = _ui.value.selectedTrackId
        return p.tracks.firstOrNull { it.id == armed && it.kind != TrackKind.Beat }
            ?: p.tracks.firstOrNull { it.id == sel && it.kind != TrackKind.Beat && it.audioFile == null }
    }

    fun addTrack(pid: String, name: String, kind: TrackKind, durationSec: Float = 0f, file: String? = null): String? {
        val p = project(pid) ?: return null
        addGate(p.tracks, kind)?.let { notify(it); return null }
        val t = Track(name = name, kind = kind, colorIndex = p.tracks.size % 6, durationSec = durationSec, audioFile = file)
        commit(p.copy(tracks = p.tracks + t))
        _ui.update { it.copy(selectedTrackId = t.id) }
        return t.id
    }
    fun importAudio(pid: String, uri: Uri, asBeat: Boolean) {
        val kind = if (asBeat) TrackKind.Beat else TrackKind.Vocal
        project(pid)?.let { p -> addGate(p.tracks, kind)?.let { notify(it); return } }
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            showProcessing(if (asBeat) "Adding beat…" else "Adding audio…", "Preparing the file")
            try {
                val name = withContext(Dispatchers.IO) {
                    runCatching {
                        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0) else null
                        }
                    }.getOrNull()?.substringBeforeLast('.')
                } ?: "Imported audio"
                _ui.update { it.copy(processingDetail = name) }
                val dest = File(store.audioDir(pid), "import-${System.currentTimeMillis()}.wav")
                withContext(Dispatchers.IO) {
                    runCatching {
                        AudioImporter.toWav(ctx, uri, dest) { fraction ->
                            val percent = (fraction * 100f).toInt().coerceIn(0, 99)
                            _ui.update { state -> if (state.processing == null) state else state.copy(processingDetail = "$name · decoding $percent%") }
                        }
                    }
                }.onSuccess { dur ->
                    _ui.update { state -> if (state.processing == null) state else state.copy(processingDetail = "$name · adding to timeline…") }
                    addTrack(pid, name, if (asBeat) TrackKind.Beat else TrackKind.Vocal, dur, dest.absolutePath)
                }.onFailure { error ->
                    dest.delete()
                    notify(error.message?.takeIf { it.isNotBlank() }?.let { "Couldn't import audio: $it" } ?: "Couldn't read that audio file")
                }
            } finally {
                hideProcessing()
            }
        }
    }
    /** Deletes the whole lane (every clip in it). */
    fun removeTrack(pid: String, tid: String) = edit(pid, touch = true) { p ->
        val lane = p.tracks.firstOrNull { it.id == tid }?.lane ?: return@edit p
        p.copy(tracks = p.tracks.filterNot { it.lane == lane })
    }
    /** Deletes one clip; the other clips in its lane stay. */
    fun removeClip(pid: String, tid: String) = edit(pid, touch = true) { p -> p.copy(tracks = p.tracks.filterNot { it.id == tid }) }
    fun renameTrack(pid: String, tid: String, name: String) = editTrack(pid, tid) { it.copy(name = name.trim().ifEmpty { it.name }) }
    fun setVolume(pid: String, tid: String, v: Float) = editLane(pid, tid) { it.copy(volume = VolumeScale.clamp(v)) }
    /** The FX page's volume, kept apart from the Studio fader: the two multiply (their dB add up). */
    fun setFxVolume(pid: String, tid: String, v: Float) = editLane(pid, tid) { it.copy(clipVolume = VolumeScale.clamp(v)) }
    /** Live mixer slider updates share the snapshot created at the start of the gesture. */
    fun setVolumeLive(pid: String, tid: String, v: Float) {
        val p = project(pid) ?: return
        val lane = p.tracks.firstOrNull { it.id == tid }?.lane ?: return
        val updated = p.copy(tracks = p.tracks.map { if (it.lane == lane) it.copy(volume = VolumeScale.clamp(v)) else it })
        commit(updated, touch = false, recordHistory = false)
    }
    fun setPan(pid: String, tid: String, v: Float) = editLane(pid, tid) { it.copy(pan = v.coerceIn(-1f, 1f)) }
    /** Live pan slider updates share the snapshot created at the start of the gesture (see [beginClipEditHistory]). */
    fun setPanLive(pid: String, tid: String, v: Float) {
        val p = project(pid) ?: return
        val lane = p.tracks.firstOrNull { it.id == tid }?.lane ?: return
        commit(p.copy(tracks = p.tracks.map { if (it.lane == lane) it.copy(pan = v.coerceIn(-1f, 1f)) else it }), touch = false, recordHistory = false)
    }
    fun toggleMute(pid: String, tid: String) = edit(pid) { p ->
        val lane = p.tracks.firstOrNull { it.id == tid }?.lane ?: return@edit p
        val v = !p.tracks.first { it.lane == lane }.muted
        p.copy(tracks = p.tracks.map { if (it.lane == lane) it.copy(muted = v) else it })
    }
    fun toggleSolo(pid: String, tid: String) = edit(pid) { p ->
        val lane = p.tracks.firstOrNull { it.id == tid }?.lane ?: return@edit p
        val v = !p.tracks.first { it.lane == lane }.solo
        p.copy(tracks = p.tracks.map { if (it.lane == lane) it.copy(solo = v) else it })
    }
    fun setOffset(pid: String, tid: String, ms: Int) = editTrack(pid, tid) { it.copy(offsetMs = ms.coerceIn(-2000, 2000)) }
    fun nudgeOffset(pid: String, tid: String, deltaMs: Int) = editTrack(pid, tid) { it.copy(offsetMs = (it.offsetMs + deltaMs).coerceIn(-2000, 2000)) }
    /** Timeline move (lift-and-drag, Snap to start, Time Shift): one undo step, any position from time 0 on (it stops at the track label edge). */
    fun setClipOffset(pid: String, tid: String, ms: Int) = editTrack(pid, tid) { it.copy(offsetMs = ms.coerceIn(0, 600_000)) }
    /** Live Time Shift: the clip follows the slider. The undo step is taken when the sheet opens (see beginClipEditHistory). */
    fun setClipOffsetLive(pid: String, tid: String, ms: Int) {
        val p = project(pid) ?: return
        commit(p.copy(tracks = p.tracks.map { if (it.id == tid) it.copy(offsetMs = ms.coerceIn(-2000, 600_000)) else it }), touch = false, recordHistory = false)
    }
    /** Timeline crop: trim in/out and the matching start position change together, so the audio stays where it was. One undo step. */
    fun cropClip(pid: String, tid: String, trimStartMs: Int, trimEndMs: Int, offsetMs: Int) = editTrack(pid, tid) { t ->
        val maxMs = (t.durationSec * 1000).toInt().coerceAtLeast(0)
        val s = trimStartMs.coerceIn(0, maxMs)
        val e = trimEndMs.coerceIn(0, (maxMs - s - 10).coerceAtLeast(0))
        val avail = (maxMs - s - e).coerceAtLeast(0)
        val fi = t.fadeInMs.coerceIn(0, avail)
        t.copy(trimStartMs = s, trimEndMs = e, offsetMs = offsetMs.coerceIn(-2000, 600_000), fadeInMs = fi, fadeOutMs = t.fadeOutMs.coerceIn(0, (avail - fi).coerceAtLeast(0)))
    }
    /**
     * Paste a copy of a clip at [atMs] into the lane of [intoTid] (the lane that was picked), so it sits on that track at that spot.
     * It takes the lane's volume, pan, mute, solo and effects like every other clip there, and it overwrites whatever it covers in that lane
     * (clips underneath are trimmed, split around it, or removed if fully covered). A beat can't go into a vocal lane (or the other
     * way round); then it becomes a new layer right under that lane instead. Without [intoTid] it goes to the end as a new layer.
     */
    fun pasteTrackAt(pid: String, sourceTid: String, atMs: Int, intoTid: String? = null) = edit(pid, touch = true) { p ->
        val t = p.tracks.firstOrNull { it.id == sourceTid } ?: return@edit p
        val at = atMs.coerceIn(0, 600_000)
        val target = intoTid?.let { a -> p.tracks.firstOrNull { it.id == a } }
        val base = t.copy(id = uid(), name = "${t.name} copy", laneId = null, offsetMs = at, createdAt = System.currentTimeMillis())
        val list = p.tracks.toMutableList()
        if (target == null) { list.add(base); return@edit p.copy(tracks = list) }
        val lane = target.lane
        if ((t.kind == TrackKind.Beat) != (target.kind == TrackKind.Beat)) {
            list.add(list.indexOfLast { it.lane == lane } + 1, base)
            return@edit p.copy(tracks = list)
        }
        val copy = base.copy(
            laneId = lane, colorIndex = target.colorIndex, volume = target.volume, pan = target.pan, muted = target.muted, solo = target.solo,
            effects = target.effects, automationEnabled = target.automationEnabled,
            automationStartVolume = target.automationStartVolume, automationEndVolume = target.automationEndVolume,
            premiumUses = (t.premiumUses - t.premiumUses.laneRows().toSet() + target.premiumUses.laneRows()).distinctBy { it.id },
        )
        // Overwrite: whatever the pasted clip covers in this lane is cut away (trimmed, split or removed).
        val pastedLen = ClipOverwrite.visibleLenMs(copy)
        val (carved, insertAt) = if (pastedLen > 0) ClipOverwrite.carve(p.tracks, lane, at, at + pastedLen) else p.tracks to (list.indexOfLast { it.lane == lane } + 1)
        val result = carved.toMutableList().also { it.add(insertAt, copy) }
        p.copy(tracks = result)
    }
    fun playFromStart() { if (!focusOrNotify()) return; engine.seek(0f); engine.play(); releaseFocusIfIdleSoon() }
    /** Start one undoable gesture/edit session (used by continuous fade controls). */
    fun beginClipEditHistory(pid: String) {
        val current = project(pid) ?: return
        val stack = undoStacks.getOrPut(pid) { ArrayDeque() }
        if (stack.lastOrNull() != current) {
            stack.addLast(current)
            while (stack.size > 60) stack.removeFirst()
        }
        redoStacks.getOrPut(pid) { ArrayDeque() }.clear()
        refreshHistoryState(pid)
    }
    /** Live fade preview updates without adding one undo snapshot per slider tick. */
    fun setClipFadesLive(pid: String, tid: String, fadeInMs: Int, fadeOutMs: Int, markAuto: Boolean = false, autoStrength: Int? = null) {
        val p = project(pid) ?: return
        val updated = p.copy(tracks = p.tracks.map { t ->
            if (t.id != tid) t else {
                val maxMs = (t.durationSec * 1000).toInt().coerceAtLeast(0)
                val start = t.trimStartMs.coerceIn(0, maxMs)
                val end = t.trimEndMs.coerceIn(0, (maxMs - start).coerceAtLeast(0))
                val available = (maxMs - start - end).coerceAtLeast(0)
                val fi = fadeInMs.coerceIn(0, minOf(2000, available))
                val fo = fadeOutMs.coerceIn(0, minOf(2000, (available - fi).coerceAtLeast(0)))
                t.copy(fadeInMs = fi, fadeOutMs = fo, autoFadeStrength = if (markAuto) autoStrength else t.autoFadeStrength)
            }
        })
        commit(updated, touch = false, recordHistory = false)
    }
    fun setClipEdits(pid: String, tid: String, startMs: Int? = null, endMs: Int? = null, fadeInMs: Int? = null, fadeOutMs: Int? = null) = editTrack(pid, tid) { t ->
        val maxMs = (t.durationSec * 1000).toInt().coerceAtLeast(0)
        val start = (startMs ?: t.trimStartMs).coerceIn(0, maxMs)
        val end = (endMs ?: t.trimEndMs).coerceIn(0, (maxMs - start).coerceAtLeast(0))
        t.copy(trimStartMs = start, trimEndMs = end,
            fadeInMs = (fadeInMs ?: t.fadeInMs).coerceIn(0, (maxMs - start - end).coerceAtLeast(0)),
            fadeOutMs = (fadeOutMs ?: t.fadeOutMs).coerceIn(0, (maxMs - start - end).coerceAtLeast(0)))
    }
    /**
     * Splits a clip at [atMs] on the timeline (the playhead). Both halves stay in the clip's lane.
     * The playhead must be over the clip, with at least 200 ms on each side of the cut.
     */
    fun splitTrack(pid: String, tid: String, atMs: Int) = edit(pid, touch = true) { p ->
        val t = p.tracks.firstOrNull { it.id == tid } ?: return@edit p
        val available = (t.durationSec * 1000).toInt() - t.trimStartMs - t.trimEndMs
        val cut = atMs - t.offsetMs
        if (cut < 200 || cut > available - 200) {
            notify("Move the playhead over the clip to split it")
            return@edit p
        }
        val lane = t.lane
        val left = t.copy(laneId = lane, trimEndMs = t.trimEndMs + available - cut, fadeOutMs = 0)
        val right = t.copy(id = uid(), name = "${t.name} (part 2)", laneId = lane, offsetMs = t.offsetMs + cut, trimStartMs = t.trimStartMs + cut, fadeInMs = 0, createdAt = System.currentTimeMillis())
        p.copy(tracks = p.tracks.flatMap { if (it.id == tid) listOf(left, right) else listOf(it) })
    }
    fun moveTrack(pid: String, tid: String, direction: Int) = edit(pid, touch = true) { p ->
        val i = p.tracks.indexOfFirst { it.id == tid }; val j = (i + direction).coerceIn(0, p.tracks.lastIndex)
        if (i < 0 || i == j) p else p.copy(tracks = p.tracks.toMutableList().also { val v = it.removeAt(i); it.add(j, v) })
    }
    /** The project's content in ms: from the first clip's start to the last clip's end. Used for the crop lines. */
    fun contentSpanMs(p: Project): Pair<Int, Int> {
        val clips = p.tracks.filter { it.audioFile != null }
        if (clips.isEmpty()) return 0 to 0
        val start = clips.minOf { it.offsetMs }.coerceAtLeast(0)
        val end = clips.maxOf { it.offsetMs + ((it.durationSec * 1000).toInt() - it.trimStartMs - it.trimEndMs).coerceAtLeast(0) }
        return start to end
    }

    /**
     * Moves one of the two project crop lines (all tracks together). The start stays at least 500 ms before the end;
     * the end stays at least 500 ms after the start. A line dragged back to the content edge is the default again.
     * [live] updates during a drag, without an undo step per tick.
     */
    fun setCropBound(pid: String, start: Boolean, ms: Int, live: Boolean = false) {
        val p = project(pid) ?: return
        val (cs, ce) = contentSpanMs(p)
        var s = p.cropStartMs
        var e = p.cropEndMs
        if (start) {
            val hi = ((e ?: ce) - 500).coerceAtLeast(0)
            s = ms.coerceIn(0, hi)
        } else {
            val lo = (s ?: cs) + 500
            e = if (ce <= lo) ce else ms.coerceIn(lo, ce)
        }
        if (e != null && e >= ce) e = null
        commit(p.copy(cropStartMs = s, cropEndMs = e), touch = !live, recordHistory = !live)
    }

    /**
     * Merges two clips into one. Both keep their places on the timeline; the space between them becomes silence.
     * Clips from the same lane keep that lane's settings. Clips from different lanes are baked with their own settings,
     * and the merged clip gets its own lane with default settings.
     */
    fun mergeClips(pid: String, aId: String, bId: String) {
        val p = project(pid) ?: return
        val a0 = p.tracks.firstOrNull { it.id == aId } ?: return
        val b0 = p.tracks.firstOrNull { it.id == bId } ?: return
        if (a0.kind == TrackKind.Beat || b0.kind == TrackKind.Beat) { notify("Beat clips can't be merged"); return }
        if (a0.audioFile == null || b0.audioFile == null) { notify("Both clips need audio to merge"); return }
        if (_ui.value.vocalBusy != null || engine.state.value.recording || engine.state.value.playing) { notify("Stop recording or playback before merging"); return }
        val sameLane = a0.lane == b0.lane
        val poller = beginVocalJob("Merging clips…")
        viewModelScope.launch {
            val rate = AudioHost.offlineRate()
            val out = File(store.audioDir(pid), "merge-${uid()}.wav")
            // Same lane: the lane's settings stay on the merged clip, so they are left out of the render (no double processing).
            val probe = listOf(a0, b0).map { t ->
                if (sameLane) t.copy(volume = 1f, pan = 0f, muted = false, solo = false, effects = emptyMap(), automationEnabled = false, laneId = null)   // each clip keeps its own clipVolume: it is baked into the merged audio
                else t.copy(solo = false, laneId = null)
            }
            val len = AudioHost.renderLock.withLock {
                runCatching { OfflineRenderer.renderMix(p.copy(tracks = probe, cropStartMs = null, cropEndMs = null), rate, out) }.getOrNull()
            }
            if (len == null || !out.isFile) {
                out.delete(); endVocalJob(poller)
                notify("Couldn't merge these clips")
                return@launch
            }
            val durMs = (len * 1000f).toInt()
            val startMs = minOf(a0.offsetMs, b0.offsetMs)
            val endMs = maxOf(a0.offsetMs + (a0.durationSec * 1000).toInt() - a0.trimStartMs - a0.trimEndMs,
                              b0.offsetMs + (b0.durationSec * 1000).toInt() - b0.trimStartMs - b0.trimEndMs)
            val base = if (a0.offsetMs <= b0.offsetMs) a0 else b0
            var merged = base.copy(
                id = uid(), laneId = if (sameLane) a0.laneId else null,
                audioFile = out.absolutePath, sourceFile = null, durationSec = len,
                offsetMs = startMs, trimStartMs = startMs, trimEndMs = (durMs - endMs).coerceAtLeast(0),
                fadeInMs = 0, fadeOutMs = 0, clipVolume = 1f, createdAt = System.currentTimeMillis(),
            )
            val used = a0.premiumUses + b0.premiumUses
            // Audio renders are now part of the merged file; lane settings stay live only for a same-lane merge.
            val rows = if (sameLane) used.laneRows() + (used - used.laneRows().toSet()).baked() else used.baked()
            merged = merged.copy(premiumUses = rows.distinctBy { it.id })
            if (!sameLane) merged = merged.copy(volume = 1f, pan = 0f, muted = false, solo = false, effects = emptyMap(),
                automationEnabled = false, automationStartVolume = 1f, automationEndVolume = 1f)
            edit(pid, touch = true) { cur ->
                val ids = setOf(a0.id, b0.id)
                val at = cur.tracks.take(cur.tracks.indexOfFirst { it.id == base.id }.coerceAtLeast(0)).count { it.id !in ids }
                val rest = cur.tracks.filterNot { it.id in ids }.toMutableList()
                rest.add(at.coerceAtMost(rest.size), merged)
                cur.copy(tracks = rest)
            }
            endVocalJob(poller)
            ack("Clips merged · the gap between them is silence")
        }
    }
    fun setAutomation(pid: String, tid: String, enabled: Boolean? = null, start: Float? = null, end: Float? = null) = editLane(pid, tid) { t ->
        t.copy(automationEnabled = enabled ?: t.automationEnabled, automationStartVolume = VolumeScale.clamp(start ?: t.automationStartVolume), automationEndVolume = VolumeScale.clamp(end ?: t.automationEndVolume))
    }
    fun arm(tid: String?) = _ui.update { it.copy(armedTrackId = if (it.armedTrackId == tid) null else tid) }
    fun duplicateTrack(pid: String, tid: String) = edit(pid, touch = true) { p ->
        val t = p.tracks.firstOrNull { it.id == tid } ?: return@edit p
        p.copy(tracks = p.tracks + t.copy(id = uid(), name = "${t.name} copy", laneId = null, createdAt = System.currentTimeMillis()))
    }

    // ---------- effects ----------
    fun toggleEffect(pid: String, tid: String, key: String) = editLane(pid, tid) { t ->
        val cur = t.effects[key] ?: EffectState()
        val enabled = !cur.enabled
        val out = t.copy(effects = t.effects + (key to cur.copy(enabled = enabled)))
        if (enabled && fxDef(key).pro && out.premiumUses.none { it.id == "effect:$key" }) out.withPremium("effect:$key", fxDef(key).name, PremiumKind.Effect) else out
    }
    fun setEffectAmount(pid: String, tid: String, key: String, amount: Int) = editLane(pid, tid) { t ->
        val cur = t.effects[key] ?: EffectState()
        val out = t.copy(effects = t.effects + (key to cur.copy(enabled = true, amount = amount.coerceIn(0, 100))))   // the preset stays selected: it decides the character, Amount only its strength
        if (fxDef(key).pro && out.premiumUses.none { it.id == "effect:$key" }) out.withPremium("effect:$key", fxDef(key).name, PremiumKind.Effect) else out
    }
    /** Live strength while a slider drags: no undo step per tick (see beginClipEditHistory). */
    fun setEffectAmountLive(pid: String, tid: String, key: String, amount: Int) {
        val p = project(pid) ?: return
        val lane = p.tracks.firstOrNull { it.id == tid }?.lane ?: return
        commit(p.copy(tracks = p.tracks.map { t ->
            if (t.lane != lane) t else {
                val cur = t.effects[key] ?: EffectState()
                val out = t.copy(effects = t.effects + (key to cur.copy(enabled = true, amount = amount.coerceIn(0, 100))))
                val def = fxDef(key)
                if (def.pro && out.premiumUses.none { it.id == "effect:$key" }) out.withPremium("effect:$key", def.name, PremiumKind.Effect) else out
            }
        }), touch = false, recordHistory = false)
    }
    fun applyPreset(pid: String, tid: String, key: String, preset: String) = editLane(pid, tid) { t ->
        val cur = t.effects[key] ?: EffectState()
        val out = t.copy(effects = t.effects + (key to cur.copy(enabled = true, preset = preset, amount = (PRESET_AMOUNT[preset] ?: cur.amount).coerceIn(0, 100))))
        if (fxDef(key).pro && out.premiumUses.none { it.id == "effect:$key" }) out.withPremium("effect:$key", fxDef(key).name, PremiumKind.Effect) else out
    }
    fun setEffectMix(pid: String, tid: String, key: String, mix: Int) = editLane(pid, tid) { t ->
        val cur = t.effects[key] ?: EffectState()
        val out = t.copy(effects = t.effects + (key to cur.copy(enabled = true, mix = mix.coerceIn(0, 100))))
        if (fxDef(key).pro && out.premiumUses.none { it.id == "effect:$key" }) out.withPremium("effect:$key", fxDef(key).name, PremiumKind.Effect) else out
    }
    fun applyPhoneProCard(pid: String, tid: String, card: PhoneProCard, pro: Boolean = true) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Premium vocal cards are for vocal tracks"); return }
        val tuneStrength = card.tuneStrength
        if (tuneStrength != null) {
            replaceVocalFile(pid, tid, card.name, { src, dst ->
                val pr = project(pid) ?: return@replaceVocalFile false
                NativeBridge.nVocal(src.absolutePath, dst.absolutePath, 1, pr.musicalKey.replace('♯', '#'), pr.scale, OboeAudioEngine.strong((tuneStrength * 100).roundToInt()), retuneMs((tuneStrength * 100).roundToInt()), 0f, 0, 0, false)
            })
        } else {
            val cardId = "card:${premiumSlug(card.name)}"
            editLane(pid, tid) { track ->
                val fx = track.effects.toMutableMap()
                card.levels.forEach { (key, amount) ->
                    val old = fx[key] ?: EffectState()
                    fx[key] = old.copy(enabled = true, amount = amount, preset = card.presets[key] ?: old.preset, mix = card.mixes[key] ?: old.mix)
                }
                if (card.autoPan) fx["autopan"] = EffectState(true, 100, card.presets["autopan"] ?: "Smooth sweep", 100)
                val out = track.copy(effects = fx, pan = card.pan ?: if (card.autoPan) 0f else track.pan)
                if (pro) out.withPremium(cardId, card.name, PremiumKind.Chain) else out
            }
            notify("${card.name} on")
        }
    }

    // ---------- FX page chips: tap to apply, tap again to remove ----------
    fun applyFxChip(pid: String, tid: String, chip: FxChip) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Effects here are for vocal tracks"); return }
        when (val a = chip.act) {
            is FxAct.Card -> {
                if (chainStillActive(t, a.card)) {
                    editLane(pid, tid) { tr ->
                        tr.copy(
                            effects = tr.effects.mapValues { (k, e) -> if (k in a.card.levels) e.copy(enabled = false) else e },
                            pan = if (a.card.pan != null) 0f else tr.pan,
                        )
                    }
                    notify("${chip.label} off")
                } else applyPhoneProCard(pid, tid, a.card, pro = chip.pro)
            }
            is FxAct.Preset -> {
                if (a.key == "autopan" && a.preset.startsWith(AUTOPAN_PREFIX)) { toggleAutoPan(pid, tid); return }
                val cur = t.effects[a.key]
                if (cur?.enabled == true && cur.preset == a.preset) { toggleEffect(pid, tid, a.key); notify("${chip.label} off") }
                else { applyPreset(pid, tid, a.key, a.preset); notify("${chip.label} on") }
            }
            is FxAct.Tune -> {
                val v = t.voiceUi()
                val off = if (t.audioFile == null) _ui.value.liveTune == a.strength else v.tuneLabel == chip.label
                _ui.update { it.copy(liveTune = if (off) 0 else a.strength) }
                if (t.audioFile == null) { notify("${chip.label} ${if (off) "off" else "on for Monitor and the next take"}"); return }
                setVoice(pid, t, chip.pro, tune = if (off) 0 else a.strength, tuneLabel = if (off) null else chip.label, shift = null, shiftLabel = null)
            }
            is FxAct.Shift -> {
                val v = t.voiceUi()
                if (t.audioFile == null) {
                    // Nothing recorded yet: store it as the track's pitch effect, so Monitor plays it and the take gets it.
                    val name = "Shift ${a.semitones} st" + if (chip.pro) " (Pro)" else ""
                    val off = a.semitones == 0 || t.effects["pitch"]?.let { it.enabled && it.preset == name } == true
                    editLane(pid, tid) {
                        it.copy(effects = if (off) it.effects - "pitch"
                            else it.effects + ("pitch" to EffectState(true, OboeAudioEngine.shiftAmount(a.semitones.toFloat()), name)))
                    }
                    notify("${chip.label} ${if (off) "off" else "on for Monitor and the next take"}")
                    return
                }
                val off = a.semitones == 0 || v.shiftLabel == chip.label
                setVoice(pid, t, chip.pro, tune = null, tuneLabel = null, shift = if (off) 0 else a.semitones, shiftLabel = if (off) null else chip.label)
            }
        }
    }

    // ---------- Auto panning (the Panning chip's card on the FX page) ----------
    /** Auto panning's presets are "Rate 1".."Rate 12": the step sets the speed in the native DSP and Amount is the strength (width). */
    private fun autoPanOf(t: Track): EffectState? = t.effects["autopan"]?.takeIf { it.preset?.startsWith(AUTOPAN_PREFIX) == true }
    fun toggleAutoPan(pid: String, tid: String) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        val cur = autoPanOf(t)
        if (cur?.enabled == true) {
            editLane(pid, tid) { it.copy(effects = it.effects + ("autopan" to cur.copy(enabled = false))) }
            notify("Panning off")
        } else {
            editLane(pid, tid) { it.copy(effects = it.effects + ("autopan" to EffectState(true, cur?.amount ?: 70, cur?.preset ?: "${AUTOPAN_PREFIX}5", 100))) }
            notify("Panning on")
        }
    }
    /** Speed step 1..12 (the + and - buttons). Turns auto panning on if it was off. */
    fun setAutoPanSpeed(pid: String, tid: String, step: Int) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        val cur = autoPanOf(t)
        editLane(pid, tid) { it.copy(effects = it.effects + ("autopan" to EffectState(true, cur?.amount ?: 70, "$AUTOPAN_PREFIX${step.coerceIn(1, 12)}", 100))) }
    }
    /** Strength 0..100: how far the sound travels to each side. Turns auto panning on if it was off. */
    fun setAutoPanStrength(pid: String, tid: String, strength: Int) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        val cur = autoPanOf(t)
        editLane(pid, tid) { it.copy(effects = it.effects + ("autopan" to EffectState(true, strength.coerceIn(0, 100), cur?.preset ?: "${AUTOPAN_PREFIX}5", 100))) }
    }

    /** The Strong Auto Tune slider on the FX page: sets the tune strength 0..100 (0 = Off) when the thumb is released. */
    fun setAutoTune(pid: String, tid: String, strength: Int) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Auto Tune is for vocal tracks"); return }
        val s = strength.coerceIn(0, 100)
        _ui.update { it.copy(liveTune = s) }
        if (t.audioFile == null) return   // nothing recorded yet: heard in Monitor, applied to the next take
        setVoice(pid, t, true, tune = s, tuneLabel = if (s > 0) "Auto Tune $s%" else null, shift = null, shiftLabel = null)
    }

    /**
     * Re-renders the track's voice from the take before the voice stage: pitch shift first, then Auto Tune to the project's key, then the Auto tools
     * that are on (see [renderPipeline]). Passing null for [tune] or [shift] keeps that part as it is.
     */
    private fun setVoice(pid: String, t: Track, pro: Boolean, tune: Int?, tuneLabel: String?, shift: Int?, shiftLabel: String?) {
        val prev = t.voiceUi()
        val next = VoiceUi(
            tune = tune ?: prev.tune, shift = shift ?: prev.shift,
            tuneLabel = if (tune != null) tuneLabel else prev.tuneLabel,
            shiftLabel = if (shift != null) shiftLabel else prev.shiftLabel,
        )
        val (base, r) = pipelineStart(t) ?: run { notify("This track has no recorded audio"); return }
        renderPipeline(pid, t, "Voice", base, next.tune, next.tuneLabel, next.shift, next.shiftLabel, r?.steps.orEmpty(), pro, null) {
            val st = if (next.shift > 0) "+${next.shift} st" else "${next.shift} st"
            notify("Voice updated · Auto Tune ${if (next.tune > 0) "${next.tune}%" else "off"} · $st")
        }
    }

    fun applyGenre(pid: String, tid: String, preset: GenrePreset) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Genre presets are for voice tracks, not the beat"); return }
        editLane(pid, tid) { it.copy(effects = applyGenrePreset(it.effects, preset)) }
        ack("${preset.name} applied")
    }
    fun resetTrackEffects(pid: String, tid: String) = editLane(pid, tid) { it.copy(effects = emptyMap(), volume = 1f, clipVolume = 1f, pan = 0f) }
    fun resetAllTracks(pid: String) = edit(pid) { p -> p.copy(tracks = p.tracks.map { it.copy(effects = emptyMap(), volume = 1f, clipVolume = 1f, pan = 0f) }) }

    // ---------- saved settings ----------
    fun saveAllSettings(pid: String) = edit(pid) { p ->
        val snaps = p.tracks.map { SavedSetting(trackId = it.id, trackName = it.name, volume = it.volume, pan = it.pan, effects = it.effects) }
        p.copy(savedSettings = (snaps + p.savedSettings).take(60))
    }
    fun restoreSetting(pid: String, s: SavedSetting) = editLane(pid, s.trackId) { it.copy(volume = s.volume, pan = s.pan, effects = s.effects) }
    fun deleteSetting(pid: String, id: String) = edit(pid) { p -> p.copy(savedSettings = p.savedSettings.filterNot { it.id == id }) }

    // ---------- recording / transport ----------
    /** Where on the timeline the running take started (the playhead when Record was pressed). The take is placed here, and the beat plays from here. */
    @Volatile var recordStartSec: Float = 0f
        private set
    private var stoppingRecording = false
    private var startingRecording = false
    private var cancelRecordStart = false
    fun toggleRecord(pid: String) {
        if (engine.state.value.recording) {
            // Finalising WAV flushes and joins the disk-writer thread. Never do that on the UI thread.
            stopAndCommitRecording(pid, null)
        } else {
            if (startingRecording || stoppingRecording) return
            if (takeTarget(pid) == null) {
                addGate(project(pid)?.tracks.orEmpty(), TrackKind.Vocal)?.let { gate ->
                    notify(if (_ui.value.planKnown && gate == trackLimitMessage(TrackKind.Vocal)) "Your one layer is already used. Arm it (R) to record over it, or upgrade to Onion Pro for up to $PRO_LAYER_LIMIT layers" else gate)
                    return
                }
            }
            if (!focusOrNotify()) return
            if (ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                notify("Microphone permission is needed to record. Allow it in Android settings and try again")
                return
            }
            recordingPid = pid
            // Monitoring needs a wired/USB route; Bluetooth is too slow to sing along to live.
            val hp = Headphones.monitorSafe(audioManager)
            if (_ui.value.monitorOn && !hp) {
                _ui.update { it.copy(monitorOn = false) }
                notify(Headphones.monitorBlockReason(audioManager)?.let { "Input monitoring is off. $it" } ?: "Input monitoring is off")
            }
            // Bluetooth output is heard late; the engine shifts the take by an estimate of that delay.
            val btMs = Headphones.routeLatencyMs(audioManager)
            engine.setRouteLatencyMs(btMs)
            if (btMs > 0f)
                notify("Bluetooth headphones delay the beat by about ${btMs.toInt()} ms. Onion shifts the take to match, but wired headphones keep it tighter")
            else if (Headphones.bluetoothInUse(audioManager))
                notify("Bluetooth is connected, so the beat may play late. Disconnect it or use wired headphones for a tight take")
            startingRecording = true
            cancelRecordStart = false
            val startAt = engine.state.value.positionSec.coerceAtLeast(0f)   // recording begins at the playhead, not at 0
            recordStartSec = startAt
            viewModelScope.launch {
                // Opening Android's input stream can block while the audio route is negotiated.
                val started = withContext(Dispatchers.IO) { engine.startRecording(store.audioDir(pid), _ui.value.monitorOn && hp, startAt) }
                startingRecording = false
                if (!started) { cancelRecordStart = false; if (!engine.state.value.playing) session.release(); notify("Couldn't open the microphone") }
                else if (cancelRecordStart) {
                    cancelRecordStart = false
                    val take = withContext(Dispatchers.IO) { engine.stopRecording() }
                    if (take.file != null) commitTake(pid, take)
                    ack("Recording saved")
                    syncMonitor()
                }
            }
        }
    }
    /**
     * Finalising the WAV flushes and joins the disk-writer thread, so it runs on IO. [why] is set when something other
     * than the Stop button ended the take (focus loss, unplug, lost microphone); the take is still saved.
     */
    private fun stopAndCommitRecording(pid: String, why: String?) {
        if (stoppingRecording) return
        stoppingRecording = true
        resumeAfterFocus = false
        notify(why ?: "Finishing recording…")
        viewModelScope.launch {
            val take = withContext(Dispatchers.IO) { engine.stopRecording() }
            stoppingRecording = false
            if (project(pid) == null) { take.file?.let { File(it).delete() }; return@launch }
            if (take.file == null) { notify(if (why != null) "$why. Nothing was recorded" else "Nothing was recorded"); return@launch }
            commitTake(pid, take)
            ack(if (why != null) "$why. Your take was saved" else "Recording saved")
            syncMonitor()   // Monitor stays on between takes
        }
    }
    /**
     * A finished take starts where the playhead was when recording began. On the armed layer it punches in: only the stretch the take
     * covers is overwritten, so a clip it crosses is split at the start spot and at the spot the playhead reached, the part between is
     * replaced, and what lies beyond stays as its own clip (see [PunchIn]; Undo brings the old audio back). An empty armed layer just takes
     * the recording. Otherwise it becomes a new vocal layer. The playhead is left where the take ended.
     */
    private fun commitTake(pid: String, take: com.dfox.onion.audio.RecordedTake) {
        val file = take.file ?: return
        if (project(pid) == null) { File(file).delete(); return }   // the project was deleted while this take was being recorded
        val startMs = (recordStartSec * 1000f).roundToInt().coerceAtLeast(0)
        val endSec = recordStartSec + take.durationSec
        // No armed layer: an empty vocal layer the user just added effects to (selected) takes the recording, so its effects are kept.
        val target = takeTarget(pid)
        if (target != null) {
            var placedId = target.id
            edit(pid) { p ->
                val lane = target.lane
                if (target.audioFile == null) {
                    p.copy(tracks = p.tracks.filterNot { it.lane == lane && it.id != target.id }.map {
                        if (it.id == target.id) it.copy(laneId = null, audioFile = file, durationSec = take.durationSec, offsetMs = startMs, sourceFile = null, render = null, autoFadeStrength = null, trimStartMs = 0, trimEndMs = 0, fadeInMs = 0, fadeOutMs = 0, premiumUses = it.premiumUses.laneRows()) else it
                    })
                } else {
                    // The new clip carries the lane's settings (fader, pan, effects) but none of the old clip's edits or render.
                    val clip = target.copy(
                        id = uid(), laneId = lane, audioFile = file, durationSec = take.durationSec, offsetMs = startMs, sourceFile = null, render = null,
                        autoFadeStrength = null, trimStartMs = 0, trimEndMs = 0, fadeInMs = 0, fadeOutMs = 0, premiumUses = target.premiumUses.laneRows(), clipVolume = target.clipVolume,
                        createdAt = System.currentTimeMillis(),
                    )
                    placedId = clip.id
                    p.copy(tracks = PunchIn.overwrite(p.tracks, lane, clip))
                }
            }
            _ui.update { it.copy(armedTrackId = null, selectedTrackId = placedId) }
            engine.seek(endSec)
            _ui.value.liveTune.takeIf { it > 0 }?.let { setAutoTune(pid, placedId, it) }
            return
        }
        // The plan can change while a take is being recorded. Check before any layer is added, and never leave the take behind
        // as a file that no track uses: it is removed and the user is told why.
        fun refuse(reason: String) { File(file).delete(); notify("Your take was not saved: $reason") }
        val gate = addGate(project(pid)?.tracks.orEmpty(), TrackKind.Vocal)
        if (gate != null) {
            refuse(if (gate == CHECKING_PLAN_MESSAGE) "still checking your plan. Record again in a moment" else "the layer limit was reached")
            return
        }
        val n = (project(pid)?.tracks?.count { it.kind == TrackKind.Vocal } ?: 0) + 1
        // The new layer keeps the effects the singer heard in Monitor (pitch is baked offline and was not part of the live sound).
        val heard = if (com.dfox.onion.data.RAW_VOCALS) emptyMap() else liveFxTrack(project(pid), _ui.value)?.effects?.filterKeys { it != "pitch" }.orEmpty()
        val nid = addTrack(pid, "Vocal $n", TrackKind.Vocal, take.durationSec, file)
        if (nid == null) { refuse("the layer limit was reached"); return }   // addTrack already refused: undo the file here too
        if (heard.isNotEmpty() || startMs > 0) edit(pid) { pr -> pr.copy(tracks = pr.tracks.map { if (it.id == nid) it.copy(effects = if (heard.isNotEmpty()) heard else it.effects, offsetMs = startMs) else it }) }
        engine.seek(endSec)
        _ui.value.liveTune.takeIf { it > 0 }?.let { setAutoTune(pid, nid, it) }
    }
    /** Stop button / leaving the Studio: a running recording is finished and kept as a take, never silently dropped. */
    fun stopAll(pid: String) {
        resumeAfterFocus = false
        if (_ui.value.monitorOn && !engine.state.value.recording) turnMonitorOff(null)   // leaving the studio closes the mic
        if (startingRecording) { cancelRecordStart = true; return }
        if (engine.state.value.recording) toggleRecord(pid) else engine.stop()
    }
    fun togglePlay() {
        if (engine.state.value.playing) { resumeAfterFocus = false; engine.pause() }
        else if (focusOrNotify()) { engine.play(); releaseFocusIfIdleSoon() }
    }

    // ---------- rendered preview ----------
    private val preview = RenderedPreview(File(app.cacheDir, "preview"))
    private val previewPlayer = PreviewPlayer(app).apply {
        onFinished = { _ui.update { it.copy(previewPlaying = false) } }
        onFocusLost = { _ui.update { it.copy(previewPlaying = false) } }
    }

    /**
     * Plays the mix as the export will render it: the same offline render, FX and automation, not the live engine.
     * The render is cached by [renderKey], so replaying an unchanged mix starts at once. Preview stays free.
     */
    fun togglePreview(pid: String) {
        // Play / pause / resume. A paused preview stays loaded, so the seek bar keeps its place; after it plays to the end the next tap
        // starts it again (the render is cached, so that is instant).
        when {
            previewPlayer.isPlaying -> { previewPlayer.pause(); _ui.update { it.copy(previewPlaying = false) }; return }
            previewPlayer.loaded && previewPlayer.resume() -> { _ui.update { it.copy(previewPlaying = true) }; return }
        }
        if (_ui.value.previewRendering) return
        val p = project(pid) ?: return
        if (p.tracks.none { it.audioFile != null }) { notify("Nothing to preview yet — record or import a track first"); return }
        _ui.update { it.copy(previewRendering = true) }
        viewModelScope.launch {
            val key = withContext(Dispatchers.IO) { renderKey(p) }
            val file = preview.fileFor(key)
            var ready = preview.isCached(key)
            if (!ready) {
                val part = preview.partFor(key)
                // Same offline renderer as the export, in its own context. Studio playback and recording are untouched.
                val sec = AudioHost.renderLock.withLock { OfflineRenderer.renderMix(p, AudioHost.offlineRate(), part) }
                ready = sec != null && withContext(Dispatchers.IO) { part.renameTo(file) }
                if (!ready) part.delete()
            }
            _ui.update { it.copy(previewRendering = false) }
            if (!ready) { notify("Preview couldn't be rendered — check there is free storage and try again"); return@launch }
            preview.prune(key)
            resultPlayer.stop(); _ui.update { it.copy(resultPlaying = false) }   // only one thing plays at a time
            val started = previewPlayer.play(file)
            _ui.update { it.copy(previewPlaying = started) }
            if (!started) notify("Couldn't play the rendered preview")
        }
    }

    fun seekPreview(ms: Int) = previewPlayer.seekTo(ms)
    fun previewPositionMs(): Int = previewPlayer.positionMs
    fun previewDurationMs(): Int = previewPlayer.durationMs

    fun stopPreview() {
        previewPlayer.stop()
        _ui.update { it.copy(previewPlaying = false) }
    }

    // ---------- export ----------
    /** Queues a mix export (WAV, MP3 or M4A). It renders in the background and survives leaving the app. */
    fun exportMix(pid: String, format: String, destination: Uri? = null, publish: Boolean = false) = enqueueExport(pid, format, destination, stems = false, publish = publish)

    /** Queues a stems export: one file per audible track, zipped. Doesn't change the library mix. */
    fun exportStems(pid: String, format: String, destination: Uri? = null, publish: Boolean = false) = enqueueExport(pid, format, destination, stems = true, publish = publish)

    /** Destination for a finished job: a document picked by the user, or the share sheet when null. */
    private val pendingSaveUri = HashMap<String, Uri>()
    private val pendingShare = HashSet<String>()
    /** Jobs saved to Music or Downloads by the export service. The service does the copy (so it works with the app closed); this only reports the result. */
    private val pendingPublishNotice = HashSet<String>()

    /** Save: renders the mix and keeps it in the app, so the song appears under Finished once the processing is done. Nothing is shared or copied elsewhere. */
    fun saveToFinished(pid: String, format: String) = enqueueExport(pid, format, null, stems = false, publish = false, toFinished = true)

    private val pendingFinishedNotice = HashSet<String>()
    private val _showFinished = MutableStateFlow(false)
    /** Set when a Save has finished: the library should come forward on its Finished tab. */
    val showFinished: StateFlow<Boolean> = _showFinished
    fun consumeShowFinished() { _showFinished.value = false }

    private fun enqueueExport(pid: String, format: String, destination: Uri?, stems: Boolean, publish: Boolean = false, toFinished: Boolean = false) {
        val p = project(pid) ?: return
        if (engine.state.value.recording) { notify("Stop recording before exporting"); return }
        if (p.tracks.none { it.audioFile != null }) { notify("Nothing to export yet — record or import a track first"); return }
        if (stems && audibleStemTracks(p.tracks).isEmpty()) { notify("No audible tracks to export. Unmute a track or check solo."); return }
        if (format == "mp3" && !Mp3Encoder.available) { notify("MP3 isn't included in this build. Choose WAV or M4A."); return }
        stopPreview()
        viewModelScope.launch {
            showProcessing(if (stems) "Exporting stems…" else if (toFinished) "Saving your song…" else "Exporting your mix…", "Getting ready", backgroundable = true)
            try {
                if (p.premiumUsed) {
                    // Never trust a cached/offline entitlement for a premium render. Ask the billing server now.
                    _ui.update { it.copy(processingDetail = "Checking Onion Pro") }
                    val verified = billing.status()
                    if (verified == null || !verified.active || verified.expiresAt <= verified.serverTime) {
                        if (verified != null) applyPro(0L, null)
                        val used = p.premiumFeatureLabels.let { l -> l.take(3).joinToString(", ") + if (l.size > 3) "…" else "" }
                        hideProcessing()
                        notify(if (verified == null) "Connect to the internet to verify Onion Pro before exporting." else "This project uses Onion Pro tools ($used). Preview is free; activate or restore Pro to export.")
                        return@launch
                    }
                    val seen = maxOf(verified.serverTime, proCache.read()?.serverTime ?: 0L)
                    proCache.save(verified.expiresAt, verified.plan?.name, seen, verified.usdNgnRate)
                    applyPro(verified.expiresAt, verified.plan?.name)
                }
                // The background job reads the project from disk, so save the current state first.
                _ui.update { it.copy(processingDetail = "Saving your project") }
                val saved = runCatching { withContext(Dispatchers.IO) { store.save(p) } }.isSuccess
                if (!saved) { hideProcessing(); notify(SAVE_FAILED_MESSAGE); return@launch }
                val toStore = publish && destination == null && MediaStorePublisher.available
                val job = ExportJob(
                    id = uid(), projectId = pid, projectName = p.name,
                    format = when (format) { "wav" -> "wav"; "mp3" -> "mp3"; else -> "m4a" }, stems = stems,
                    state = JobState.Queued, createdAt = System.currentTimeMillis(), publish = toStore,
                )
                ExportHub.add(job)
                watchedExportJob = job.id   // after add: an earlier queue update must not read the missing job as "finished"
                if (destination != null) pendingSaveUri[job.id] = destination else if (toStore) pendingPublishNotice.add(job.id) else if (toFinished) pendingFinishedNotice.add(job.id) else pendingShare.add(job.id)
                ExportService.start(getApplication())
                _ui.update { it.copy(processingDetail = "Waiting to start") }
            } catch (t: Throwable) {
                hideProcessing()
                if (t is kotlinx.coroutines.CancellationException) throw t
                notify("Couldn't start the export. Check free storage and try again.")
            }
        }
    }

    private val _deepLink = MutableStateFlow<String?>(null)
    /** Project id from an onion://project link, waiting for the library to load before it opens. */
    val deepLink: StateFlow<String?> = _deepLink
    fun openFromLink(projectId: String) { _deepLink.value = projectId }
    fun consumeDeepLink() { _deepLink.value = null }

    // ---------- export result (listen + actions) ----------
    private val _exportResult = MutableStateFlow<String?>(null)
    /** Id of a just-finished export the app should open the result page for. */
    val exportResult: StateFlow<String?> = _exportResult
    fun consumeExportResult() { _exportResult.value = null }

    private val resultPlayer = PreviewPlayer(app).apply {
        onFinished = { _ui.update { it.copy(resultPlaying = false) } }
        onFocusLost = { _ui.update { it.copy(resultPlaying = false) } }
    }
    private fun resultFile(jobId: String): File? =
        ExportHub.jobs.value.firstOrNull { it.id == jobId && it.state == JobState.Ready && !it.stems }?.file?.let { File(it) }?.takeIf { it.isFile }

    /** Play / pause / replay the finished export. */
    fun toggleResult(jobId: String) {
        when {
            resultPlayer.isPlaying -> { resultPlayer.pause(); _ui.update { it.copy(resultPlaying = false) } }
            resultPlayer.loaded && resultPlayer.resume() -> _ui.update { it.copy(resultPlaying = true) }
            else -> {
                val f = resultFile(jobId) ?: run { notify("That export file is gone. Export again."); return }
                stopPreview()
                val started = resultPlayer.play(f)
                _ui.update { it.copy(resultPlaying = started) }
                if (!started) notify("Couldn't play the exported file")
            }
        }
    }
    fun seekResult(ms: Int) = resultPlayer.seekTo(ms)
    fun resultPositionMs(): Int = resultPlayer.positionMs
    fun resultDurationMs(): Int = resultPlayer.durationMs
    fun stopResult() { resultPlayer.stop(); _ui.update { it.copy(resultPlaying = false) } }

    /** Copies a finished export to a location the user picked. */
    fun saveJobTo(jobId: String, uri: Uri) {
        val f = ExportHub.jobs.value.firstOrNull { it.id == jobId }?.file?.let { File(it) }?.takeIf { it.isFile }
        if (f == null) { notify("That export file is gone. Export again."); return }
        viewModelScope.launch {
            showProcessing("Saving to your device…", f.name)
            val copied = try {
                withContext(Dispatchers.IO) {
                    runCatching { getApplication<Application>().contentResolver.openOutputStream(uri, "w")?.use { out -> f.inputStream().use { it.copyTo(out) } } ?: error("No output stream") }.isSuccess
                }
            } finally { hideProcessing() }
            val job = ExportHub.jobs.value.firstOrNull { it.id == jobId }
            // Saving a mix from the result page keeps (or puts) the song in Finished projects, even if it was moved back since.
            if (copied && job != null && !job.stems && project(job.projectId)?.finished == false) setFinished(job.projectId, true)
            notify(if (copied) "Saved ${f.name} to your device${if (job?.stems == false) ". Moved to Finished projects" else ""}" else "Couldn't save to that location. Try another folder, or share it.")
        }
    }

    fun cancelExport(jobId: String) = ExportHub.cancelQueued(jobId)

    fun removeExport(jobId: String) = ExportHub.removeFinished(jobId)

    fun retryExport(jobId: String) {
        ExportHub.update(jobId) { it.copy(state = JobState.Queued, attempts = 0, message = null) }
        ExportService.start(getApplication())
    }

    fun shareJob(jobId: String) {
        val job = ExportHub.jobs.value.firstOrNull { it.id == jobId } ?: return
        val f = job.file?.let { File(it) }?.takeIf { it.exists() }
        if (f == null) { notify("That export file is gone. Export again."); return }
        shareFile(f, if (job.stems) "application/zip" else mixMime(job.format))
    }

    /** Opens the copy that was published to Music, in whatever player the user picks. */
    /** True when a finished project's mix is still stored in the app, so it can be downloaded without rendering again. */
    fun hasSavedMix(id: String): Boolean = project(id)?.mixFile?.let { File(it).isFile } == true

    /**
     * Downloads a finished project to the device. Android 10+: straight into Music/Onion. Android 8-9 has no such route, so the screen
     * asks for a destination and calls [saveFinishedTo]; [downloadNeedsPicker] says which. If the stored mix is gone (cleaned up), a
     * fresh one is rendered and saved the same way as the Review page's Save button.
     */
    val downloadNeedsPicker: Boolean get() = !MediaStorePublisher.available

    fun downloadFinished(id: String) {
        val p = project(id) ?: return
        val f = p.mixFile?.let { File(it) }?.takeIf { it.isFile }
        if (f == null) { exportMix(id, p.mixFormat ?: "wav", publish = true); return }
        val format = p.mixFormat ?: f.extension.ifEmpty { "wav" }
        viewModelScope.launch {
            showProcessing("Saving to your device…", PublishNames.displayName(p.name, format, false))
            val uri = try { withContext(Dispatchers.IO) { MediaStorePublisher.publish(getApplication(), f, p.name, format, false) } } finally { hideProcessing() }
            notify(if (uri != null) "Saved to ${PublishNames.placeLabel(false)}: ${PublishNames.displayName(p.name, format, false)}"
                   else "Couldn't save “${p.name}”. Check your storage space and try again.")
        }
    }

    /** Android 8-9 path: copies a finished project's stored mix to a document the user picked. */
    fun saveFinishedTo(id: String, uri: Uri) {
        val f = project(id)?.mixFile?.let { File(it) }?.takeIf { it.isFile }
        if (f == null) { notify("That mix is no longer stored on this device. Open the project and save it from Review."); return }
        viewModelScope.launch {
            showProcessing("Saving to your device…", f.name)
            val copied = try {
                withContext(Dispatchers.IO) {
                    runCatching { getApplication<Application>().contentResolver.openOutputStream(uri, "w")?.use { out -> f.inputStream().use { it.copyTo(out) } } ?: error("No output stream") }.isSuccess
                }
            } finally { hideProcessing() }
            notify(if (copied) "Saved ${f.name} to your device" else "Couldn't save to that location. Try another folder.")
        }
    }

    fun openSaved(jobId: String) {
        val job = ExportHub.jobs.value.firstOrNull { it.id == jobId } ?: return
        val uri = job.savedUri?.let(Uri::parse) ?: return
        val app = getApplication<Application>()
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (job.stems) "application/zip" else mixMime(job.format))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        // The item may have been deleted from Music since; say so instead of failing silently.
        if (runCatching { app.startActivity(view) }.isFailure) notify("Couldn't open that file. It may have been moved or deleted.")
    }

    /** Runs on every queue change. Writes finished mixes back to their project and delivers results the user asked for. */
    private fun onExportJobs(jobs: List<ExportJob>) {
        _ui.update { it.copy(exportJobs = jobs, exporting = jobs.any { j -> j.active }) }
        watchedExportJob?.let { wid ->
            val w = jobs.firstOrNull { it.id == wid }
            when {
                w == null || !w.active -> {   // finished (Ready/Failed) or removed
                    hideProcessing()
                    // Opens the listen-and-share page for a successful export the user was waiting on.
                    if (w != null && w.state == JobState.Ready && w.file != null) {
                        if (w.id in pendingFinishedNotice) _showFinished.value = true   // Save: back to the library, on Finished
                        else _exportResult.value = w.id
                    }
                }
                w.state == JobState.Rendering -> _ui.update { it.copy(processingDetail = "Rendering and encoding") }
                else -> Unit
            }
        }
        if (!_ui.value.loaded) return   // projects not read yet; the load completion calls this again
        // Drop export files nothing refers to any more (old renders, removed jobs, deleted projects).
        val keep = jobs.mapNotNull { it.file }.toSet() + _ui.value.projects.mapNotNull { it.mixFile }
        viewModelScope.launch(Dispatchers.IO) { ExportCleanup.sweep(store.exportDir(), keep) }
        for (job in ExportQueueLogic.pendingApply(jobs)) {
            edit(job.projectId) { it.copy(finished = true, mixFormat = job.format, mixFile = job.file) }
            ExportHub.markApplied(job.id)
        }
        for (job in jobs) {
            if (job.state == JobState.Ready && pendingFinishedNotice.remove(job.id)) notify("Saved to Finished projects: ${job.projectName}")
            else if (job.state == JobState.Failed) pendingFinishedNotice.remove(job.id)
            if (job.state == JobState.Ready && pendingPublishNotice.remove(job.id)) {
                // A saved mix has already been written back to the project above (finished = true), so say where it went.
                val finishedNote = if (job.stems) "" else ". Moved to Finished projects"
                notify(if (job.savedUri != null) "Saved to ${PublishNames.placeLabel(job.stems)}: ${PublishNames.displayName(job.projectName, job.format, job.stems)}$finishedNote"
                       else "Couldn't save to ${PublishNames.placeLabel(job.stems)}. Use Share on the export instead.")
            } else if (job.state == JobState.Failed) pendingPublishNotice.remove(job.id)
            if (job.state != JobState.Ready) continue
            val uri = pendingSaveUri.remove(job.id)
            val share = pendingShare.remove(job.id)
            val f = job.file?.let { File(it) }
            if (f == null || (uri == null && !share)) continue
            if (uri == null) {
                shareFile(f, if (job.stems) "application/zip" else mixMime(job.format))
            } else viewModelScope.launch {
                val copied = withContext(Dispatchers.IO) {
                    runCatching { getApplication<Application>().contentResolver.openOutputStream(uri, "w")?.use { out -> f.inputStream().use { it.copyTo(out) } } ?: error("No output stream") }.isSuccess
                }
                notify(if (copied) "Saved ${f.name} to your device${if (job.stems) "" else ". Moved to Finished projects"}" else "Couldn't save to that location. Try another folder, or share it from Review.")
            }
        }
    }

    // ---------- vocal polish & choir ----------
    @Volatile private var vocalCancelRequested = false
    private val queuedAutoActions = mutableListOf<PendingAuto>()

    /** Stops the running vocal job. Denoise / Auto Clean abort within ~50 ms; other stages finish, and their output is discarded. The original take is kept. */
    fun cancelVocal() {
        if (_ui.value.vocalBusy == null) return
        vocalCancelRequested = true
        NativeBridge.nVocalCancel(true)
    }

    /** Arms a new vocal job: clears any old cancel, shows [msg], and returns the progress poller to cancel when the job ends. */
    private fun beginVocalJob(msg: String): Job {
        vocalCancelRequested = false
        NativeBridge.nVocalCancel(false)
        _ui.update { it.copy(vocalBusy = msg, vocalProgress = null) }
        return viewModelScope.launch {
            while (true) {
                val p = NativeBridge.nVocalProgress()
                _ui.update { if (it.vocalBusy == null) it else it.copy(vocalProgress = p.takeIf { v -> v >= 0f }) }
                delay(150)
            }
        }
    }

    private fun endVocalJob(poller: Job) {
        poller.cancel()
        NativeBridge.nVocalCancel(false)
        _ui.update { it.copy(vocalBusy = null, vocalProgress = null, pendingAuto = null) }
        drainQueuedAutoAction()
    }

    /** Replaces a vocal take with its polished version (noise clean-up, tone, parallel compression, warmth, width, soft ceiling). Always starts from the untouched take, so polishing twice never stacks. */
    fun polishTrack(pid: String, tid: String, clean: Float, power: Float, width: Float) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Polish is for vocal takes, not the beat"); return }
        val current = t.audioFile?.let(::File)?.takeIf { it.isFile } ?: run { notify("This track has no audio yet"); return }
        if (_ui.value.vocalBusy != null) return
        val base = t.sourceFile?.let(::File)?.takeIf { it.isFile } ?: current
        val poller = beginVocalJob("Polishing…")
        viewModelScope.launch {
            val dst = File(store.audioDir(pid), "polished-${uid()}.wav")
            val ok = withContext(Dispatchers.Default) { NativeBridge.nVocal(base.absolutePath, dst.absolutePath, 0, "", "", clean, power, width, 0, 0, false) }
            if (!ok) { dst.delete(); endVocalJob(poller); notify(if (vocalCancelRequested) "Polish cancelled · original kept" else "Polish failed on this take"); return@launch }
            val dur = OnionArchive.wavDurationSec(dst) ?: t.durationSec
            editLane(pid, tid) { it.copy(audioFile = dst.absolutePath, sourceFile = base.absolutePath, durationSec = dur, render = null) }
            endVocalJob(poller)
            ack("Vocal polished")
            // The polished take is the new start of the voice and Auto tool pipeline: run them again on top of it, so they stay on.
            val before = t.validRender()
            val now = project(pid)?.tracks?.firstOrNull { it.id == tid }
            if (before != null && now != null && (before.steps.isNotEmpty() || before.tune > 0 || before.shift != 0))
                renderPipeline(pid, now, "Voice and Auto tools", dst, before.tune, before.tuneLabel, before.shift, before.shiftLabel, before.steps, false, null)
        }
    }

    // Pro operations are previewable for free, matching the web app. Each use is recorded on the track in the premium
    // manifest (see PremiumManifest.kt); export checks the manifest and then server-verified Pro.

    private fun replaceVocalFile(
        pid: String, tid: String, label: String, processor: suspend (File, File) -> Boolean, premium: Boolean = true,
        fromBase: File? = null, onDone: (File) -> Unit = {}, premiumUses: List<String>? = null,
        /** Applied to each clip of the lane in the same edit that swaps the audio (so Undo steps back over both together). */
        finish: (Track, File) -> Track = { tr, _ -> tr },
    ) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Choose a vocal track first"); return }
        val current = t.audioFile?.let(::File)?.takeIf { it.isFile } ?: run { notify("This track has no recorded audio"); return }
        if (_ui.value.vocalBusy != null || engine.state.value.recording || engine.state.value.playing) { notify("Stop recording or playback before processing"); return }
        val original = t.sourceFile?.let(::File)?.takeIf { it.isFile } ?: current
        // Auto Clean always starts from the untouched take to avoid accumulating its chain. Other operations continue from the current render.
        val input = fromBase ?: if (label == "Auto Clean") original else current
        val poller = beginVocalJob("$label…")
        viewModelScope.launch {
            val dst = File(store.audioDir(pid), "${label.lowercase().replace(' ', '-')}-${uid()}.wav")
            val ok = runCatching { withContext(Dispatchers.Default) { processor(input, dst) } }.getOrDefault(false)
            if (!ok || vocalCancelRequested) {
                dst.delete(); endVocalJob(poller)
                notify(if (vocalCancelRequested) "$label cancelled · original kept" else "$label could not process this take; the original was kept")
                return@launch
            }
            val duration = OnionArchive.wavDurationSec(dst) ?: t.durationSec
            editLane(pid, tid) { tr ->
                val moved = tr.copy(audioFile = dst.absolutePath, sourceFile = original.absolutePath, durationSec = duration)
                var out = finish(moved, dst)
                // The auto tools: reset their Pro uses, then record the Pro tools still in the pipeline.
                if (premiumUses != null) out = premiumUses.fold(out.copy(premiumUses = out.premiumUses.filterNot { it.id in AUTO_PREMIUM_IDS })) { acc, l ->
                    acc.withPremium("render:${premiumSlug(l)}", l, PremiumKind.Render)
                }
                if (premium) out = out.withPremium("render:${premiumSlug(label)}", label, PremiumKind.Render)
                out
            }
            endVocalJob(poller)
            onDone(dst)
            ack("$label complete · original is recoverable")
        }
    }

    // ---------- Auto tools (FX page "Auto tools" category, and their dock sheets) ----------
    // Each render tool has a strength 0..100. The tools applied to a take form an ordered chain that is always rendered from the take as it was
    // before the first auto tool, so changing one strength never stacks on top of the last render. Pro tools are previewable for free, as before.

    /** One native pass of one auto tool at [strength] 0..100. */
    private fun runAutoStep(pid: String, key: String, strength: Int, src: File, dst: File): Boolean {
        val s = strength.coerceIn(0, 100) / 100f
        val pr = project(pid)
        val k = (pr?.musicalKey ?: "C").replace('♯', '#')
        val sc = pr?.scale ?: "Major"
        val i = src.absolutePath
        val o = dst.absolutePath
        return when (key) {
            // One float pass: de-clip, spectral denoise, plosive/breath repair, phone-mic fix, level rider, loudness, then key-aware tuning.
            "autoClean" -> NativeBridge.nVocal(i, o, 13, k, sc, .18f * s, .6f * s, .5f * s, (AUTO_CLEAN_TUNE_STRENGTH * s).roundToInt(), AUTO_CLEAN_RETUNE_MS, false)
            // Spectral denoise (STFT Wiener gain, noise profile from the quietest frames).
            "denoise" -> NativeBridge.nVocal(i, o, 6, "", "", s, 0f, 0f, 0, 0, false)
            // The whole take to the project's key and scale.
            "autoKey" -> NativeBridge.nVocal(i, o, 1, k, sc, OboeAudioEngine.strong((s * 100).roundToInt()), retuneMs((s * 100).roundToInt()), 0f, 0, 0, false)
            // Rumble cut, boxiness and harsh-presence dips, air restore.
            "phoneMic" -> NativeBridge.nVocal(i, o, 9, "", "", s, 0f, 0f, 0, 0, false)
            // De-clip, then plosive and breath control, in one float pass.
            "repair" -> NativeBridge.nVocal(i, o, 12, "", "", s, 0f, 0f, 0, 0, false)
            // Stronger native leveling and peak control.
            "autoLevel" -> NativeBridge.nVocal(i, o, 10, "", "", s, 0f, 0f, 0, 0, false)
            else -> false
        }
    }


    /** The pipeline's source take, and the pipeline itself when it still describes the audio. Otherwise a new pipeline starts at the take as it is now. */
    private fun pipelineStart(t: Track): Pair<File, TrackRender?>? {
        val r = t.validRender()
        val b = r?.base?.let(::File)?.takeIf { it.isFile }
        if (r != null && b != null) return b to r
        val cur = t.audioFile?.let(::File)?.takeIf { it.isFile } ?: return null
        return cur to null
    }

    /** One native pass of each stage, in order: pitch shift, Auto Tune, then the Auto tools. Float files between stages, one final file. */
    private fun runPipeline(pid: String, src: File, dst: File, shift: Int, tune: Int, steps: List<AutoStep>): Boolean {
        val pr = project(pid) ?: return false
        val key = pr.musicalKey.replace('♯', '#')
        val temps = ArrayList<File>()
        fun temp() = File(dst.parentFile, "pipe-${uid()}.wav").also { temps += it }
        try {
            var from = src
            if (shift != 0) {
                val o = temp()
                if (!NativeBridge.nVocal(from.absolutePath, o.absolutePath, 3, "", "", shift.toFloat(), 0f, 0f, 0, 0, false) || vocalCancelRequested) return false
                from = o
            }
            if (tune > 0) {
                val o = if (steps.isEmpty()) dst else temp()
                if (!NativeBridge.nVocal(from.absolutePath, o.absolutePath, 1, key, pr.scale, OboeAudioEngine.strong(tune), retuneMs(tune), 0f, 0, 0, false) || vocalCancelRequested) return false
                from = o
            }
            for ((idx, st) in steps.withIndex()) {
                val o = if (idx == steps.lastIndex) dst else temp()
                if (!runAutoStep(pid, st.key, st.strength, from, o) || vocalCancelRequested) return false
                from = o
            }
            if (from != dst) from.copyTo(dst, overwrite = true)
            return true
        } catch (e: java.io.IOException) { return false }
        finally { temps.forEach { it.delete() } }
    }

    /**
     * Re-renders the track from [base] through the voice stage and [steps], and saves the pipeline on the track in the same edit as the new audio.
     * [label] names the job; [premium] records the voice stage as a Pro use. [justApplied] is the Auto tool the user just changed, if any.
     */
    private fun renderPipeline(
        pid: String, t: Track, label: String, base: File, tune: Int, tuneLabel: String?, shift: Int, shiftLabel: String?,
        steps: List<AutoStep>, premium: Boolean, justApplied: AutoStep?, onDone: () -> Unit = {},
    ) {
        val proLabels = steps.mapNotNull { st -> autoTool(st.key)?.takeIf { it.pro }?.name }
        replaceVocalFile(pid, t.id, label, { src, dst -> runPipeline(pid, src, dst, shift, tune, steps) }, premium = premium, fromBase = base, premiumUses = proLabels,
            finish = { tr, dst ->
                val out = tr.copy(render = TrackRender(base.absolutePath, dst.absolutePath, tune, shift, tuneLabel, shiftLabel, steps))
                when {
                    justApplied?.key == "autoClean" -> out.copy(effects = withoutAutoCleanEffects(out).effects + autoCleanEffects(justApplied.strength))
                    // Auto Clean was in the old pipeline and is not any more: its effects go off with it.
                    tr.render?.steps?.any { it.key == "autoClean" } == true && steps.none { it.key == "autoClean" } -> withoutAutoCleanEffects(out)
                    else -> out
                }
            },
            onDone = { onDone() })
    }

    // Auto Clean's effect chain. It used to be Heavy compression, Deep bass, Strong S control and an EQ at 90, which made vocals
    // quieter, boomy, dull and squashed (measured: -3 dB level, +6 dB low end, -3 dB air). Now: moderate compression with makeup,
    // no bass boost on a voice, soft de-essing, a moderate clarity EQ and a loudness-catch limiter so the vocal comes forward.
    private val autoCleanPresets = mapOf("compressor" to "Vocal", "highpass" to "Vocal rumble cut", "gate" to "Room noise", "deesser" to "Soft S control",
        "saturation" to "Warm tape", "limiter" to "Loudness catch", "eq" to "Vocal clarity", "transient" to "Punchy attack")

    /** Auto Clean also sets the vocal effect chain; its amounts follow the strength. */
    private fun autoCleanEffects(strength: Int): Map<String, EffectState> {
        val s = strength.coerceIn(0, 100) / 100f
        // Light colour only: the Auto Clean render and StudioMic already filter and level. Gate, de-esser and limiter are manual.
        val amounts = mapOf("compressor" to 35, "eq" to 30, "saturation" to 20)
        return amounts.mapValues { (k, a) -> EffectState(true, (a * s).roundToInt().coerceAtLeast(1), autoCleanPresets[k], if (k == "saturation") 24 else 100) }
    }

    /** Removing Auto Clean switches off the effects it set, as long as they were not changed by hand since. */
    private fun withoutAutoCleanEffects(tr: Track): Track =
        tr.copy(effects = tr.effects.mapValues { (k, e) -> if (autoCleanPresets[k] != null && e.preset == autoCleanPresets[k]) e.copy(enabled = false) else e })

    /** Keep switch changes responsive while a render is running; coalesce repeated taps on the same tool. */
    private fun queueAutoAction(tid: String, key: String, strength: Int) {
        synchronized(queuedAutoActions) {
            queuedAutoActions.removeAll { it.trackId == tid && it.key == key }
            queuedAutoActions.add(PendingAuto(tid, key, strength))
            _ui.update { state -> state.copy(pendingAutos = state.pendingAutos.filterNot { it.trackId == tid && it.key == key } + PendingAuto(tid, key, strength)) }
        }
    }

    /** Start the next queued action only after the current native render has released the audio engine. */
    private fun drainQueuedAutoAction() {
        if (_ui.value.vocalBusy != null || engine.state.value.recording || engine.state.value.playing) return
        val next = synchronized(queuedAutoActions) {
            if (queuedAutoActions.isEmpty()) {
                _ui.update { it.copy(pendingAutos = emptyList()) }
                null
            } else queuedAutoActions.removeAt(0)
        } ?: return
        val p = projectForTrack(next.trackId) ?: run { drainQueuedAutoAction(); return }
        if (next.strength <= 0) removeAuto(p, next.trackId, next.key)
        else applyAuto(p, next.trackId, next.key, next.strength)
    }

    private fun projectForTrack(trackId: String): String? = _ui.value.projects.firstOrNull { p -> p.tracks.any { it.id == trackId } }?.id

    /** Applies an auto tool at [strength] 0..100 (0 takes it off). Applying a tool again with a new strength re-renders the pipeline. */
    fun applyAuto(pid: String, tid: String, key: String, strength: Int) {
        if (_ui.value.vocalBusy != null) { queueAutoAction(tid, key, strength); return }

        val tool = autoTool(key) ?: return
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.audioFile == null || t.kind == TrackKind.Beat) { notify("Select a recorded vocal first"); return }
        val s = strength.coerceIn(0, 100)
        if (s == 0) { removeAuto(pid, tid, key); return }
        if (!tool.renders) { setAutoFade(pid, tid, s, history = true); notify("${tool.name} on"); return }
        val (base, r) = pipelineStart(t) ?: run { notify("This track has no recorded audio"); return }
        val old = r?.steps.orEmpty()
        val step = AutoStep(key, s)
        val steps = if (old.any { it.key == key }) old.map { if (it.key == key) step else it } else old + step
        val idle = _ui.value.vocalBusy == null
        renderPipeline(pid, t, tool.name, base, r?.tune ?: 0, r?.tuneLabel, r?.shift ?: 0, r?.shiftLabel, steps, false, step)
        if (idle && _ui.value.vocalBusy != null) _ui.update { it.copy(pendingAuto = PendingAuto(tid, key, s)) }
    }

    /** Auto Fade: strength sets the fade lengths. [history] false while a slider is being dragged. */
    fun setAutoFade(pid: String, tid: String, strength: Int, history: Boolean) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Select a vocal take first"); return }
        val (fi, fo) = autoFadeMs(t, strength)
        if (history) beginClipEditHistory(pid)
        setClipFadesLive(pid, tid, fi, fo, markAuto = true, autoStrength = strength)
    }

    /** Takes an auto tool off. A render tool re-renders the rest of the pipeline; with nothing left it puts the take back as it was. */
    fun removeAuto(pid: String, tid: String, key: String) {
        if (_ui.value.vocalBusy != null) { queueAutoAction(tid, key, 0); return }
        val tool = autoTool(key) ?: return
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (!tool.renders) {
            if (autoStrengthOf(t, key) == null) return
            beginClipEditHistory(pid)
            setClipFadesLive(pid, tid, 0, 0, markAuto = true, autoStrength = null)
            notify("${tool.name} off")
            return
        }
        val r = t.validRender() ?: return
        if (r.steps.none { it.key == key }) return
        val base = r.base.let(::File).takeIf { it.isFile } ?: run { notify("The take from before the auto tools is gone, so ${tool.name} stays"); return }
        val steps = r.steps.filter { it.key != key }
        val keepsVoice = r.tune > 0 || r.shift != 0
        if (steps.isNotEmpty() || keepsVoice) {
            renderPipeline(pid, t, "Removing ${tool.name}", base, r.tune, r.tuneLabel, r.shift, r.shiftLabel, steps, false, null)
            return
        }
        if (_ui.value.vocalBusy != null || engine.state.value.recording || engine.state.value.playing) { notify("Stop recording or playback before processing"); return }
        editLane(pid, tid) { tr ->
            val back = tr.copy(
                audioFile = base.absolutePath, durationSec = OnionArchive.wavDurationSec(base) ?: tr.durationSec,
                sourceFile = tr.sourceFile?.takeIf { it != base.absolutePath }, render = null,
                premiumUses = tr.premiumUses.filterNot { it.id in AUTO_PREMIUM_IDS },
            )
            if (key == "autoClean") withoutAutoCleanEffects(back) else back
        }
        notify("${tool.name} off")
    }

    fun revertPolish(pid: String, tid: String) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        val orig = t.sourceFile?.let(::File)?.takeIf { it.isFile } ?: return
        editLane(pid, tid) { it.copy(audioFile = orig.absolutePath, sourceFile = null, render = null, durationSec = OnionArchive.wavDurationSec(orig) ?: it.durationSec) }
        ack("Original take restored")
    }

    /** Builds [count] harmony voices from a vocal take; each becomes its own choir track, time-locked to the original. */
    fun makeChoir(pid: String, tid: String, count: Int, inKey: Boolean) {
        val p = project(pid) ?: return
        val t = p.tracks.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Select a vocal take first"); return }
        val src = t.audioFile?.let(::File)?.takeIf { it.isFile } ?: run { notify("Select a vocal take first"); return }
        if (_ui.value.vocalBusy != null) return
        if (!_ui.value.planKnown) { notify(CHECKING_PLAN_MESSAGE); return }
        val room = layerRoom(p.tracks, isProPlan())
        if (room == 0) { notify(trackLimitMessage(TrackKind.Vocal)); return }
        val wanted = count.coerceIn(1, HARMONY_VOICES.size)
        if (wanted > room) notify("Only $room more layer${if (room > 1) "s" else ""} fit on this plan, so $room voice${if (room > 1) "s" else ""} will be added")
        val voices = HARMONY_VOICES.take(minOf(wanted, room))
        val key = p.musicalKey.replace('♯', '#')
        val poller = beginVocalJob("Building voice 1 of ${voices.size}…")
        viewModelScope.launch {
            val added = ArrayList<Track>()
            for ((i, v) in voices.withIndex()) {
                if (vocalCancelRequested) break
                _ui.update { it.copy(vocalBusy = "Building voice ${i + 1} of ${voices.size}…") }
                val dst = File(store.audioDir(pid), "choir-${v.id}-${uid()}.wav")
                val ok = withContext(Dispatchers.Default) { NativeBridge.nVocal(src.absolutePath, dst.absolutePath, 2, key, p.scale, v.semitones.toFloat(), 0f, 0f, v.degrees, v.octaves, !inKey) }
                if (!ok) { dst.delete(); continue }
                if (vocalCancelRequested) { dst.delete(); break }
                added += Track(
                    name = "${t.name} · ${v.name}", kind = TrackKind.Choir, colorIndex = (i + 1) % 6, durationSec = OnionArchive.wavDurationSec(dst) ?: t.durationSec, audioFile = dst.absolutePath,
                    volume = v.volume, pan = v.pan, offsetMs = t.offsetMs,
                    effects = mapOf("compressor" to EffectState(true, 32, "Vocal"), "highpass" to EffectState(true, 24, "Vocal rumble cut"), "reverb" to EffectState(true, 30, "Medium room", 25)),
                )
            }
            val cancelled = vocalCancelRequested
            endVocalJob(poller)
            if (cancelled) { notify("Harmony generation cancelled"); return@launch }
            if (added.isEmpty()) { notify("Harmony generation failed on this take. Try a shorter take or fewer voices."); return@launch }
            edit(pid, touch = true) { pr -> val at = pr.tracks.indexOfFirst { it.id == tid }; val l = pr.tracks.toMutableList(); l.addAll(if (at < 0) 0 else at + 1, added); pr.copy(tracks = l) }
            selectTrack(added.first().id)
            ack("${harmonyStackName(added.size)} ready: ${added.size} harmony track${if (added.size > 1) "s" else ""} added")
        }
    }

    // ---------- account & Pro ----------
    /** Pro is on only while the server's expiry is in the future; a clock rolled back can't extend it (we remember the latest time seen). */
    private fun applyPro(expiresAt: Long, plan: String?) {
        val cached = proCache.read()
        val seen = maxOf(cached?.serverTime ?: 0L, System.currentTimeMillis())
        if (cached != null && seen > cached.serverTime) proCache.save(cached.expiresAt, cached.plan, seen, cached.usdNgnRate)
        val active = expiresAt > seen
        _ui.update { it.copy(planKnown = true, proPlan = if (active) PlanId.entries.firstOrNull { p -> p.name.equals(plan, true) } else null, proExpiresAt = if (active) expiresAt else 0L) }
    }

    /** Re-checks Pro with the server (sign-in, app resume, after checkout). A cached grant is display-only offline. */
    fun refreshPro() {
        if (!auth.signedIn) return
        viewModelScope.launch {
            val st = runCatching { billing.status() }.getOrNull()   // a thrown error is treated like no answer
            if (st == null) markPlanKnown()   // offline or server error: the cache (if any) stands, and limits may now apply
            if (st != null) {
                val was = _ui.value.proPlan
                val seen = maxOf(st.serverTime, proCache.read()?.serverTime ?: 0L)
                proCache.save(if (st.active) st.expiresAt else 0L, st.plan?.name, seen, st.usdNgnRate)
                applyPro(if (st.active) st.expiresAt else 0L, st.plan?.name)
                _ui.update { it.copy(usdNgnRate = st.usdNgnRate) }
                if (was == null && st.active) notify("Onion Pro is active")
                val pendingAt = prefs.getLong("billing_pending_at", 0L)
                val previous = prefs.getLong("billing_pending_previous_expiry", 0L)
                if (pendingAt > 0L && System.currentTimeMillis() - pendingAt < 30 * 60_000L) {
                    if (st.active && st.expiresAt > previous) {
                        clearPendingPayment()
                        notify("Payment confirmed. Onion Pro is now active.")
                    } else {
                        _ui.update { it.copy(billingPending = true) }
                        confirmPendingPayment(previous)
                    }
                } else if (pendingAt > 0L) clearPendingPayment()
            }
            val history = billing.history()
            _ui.update { if (history != null) it.copy(billingTransactions = history, billingHistoryAvailable = true) else it.copy(billingHistoryAvailable = false) }
        }
    }

    private fun clearPendingPayment() {
        prefs.edit().remove("billing_pending_at").remove("billing_pending_plan")
            .remove("billing_pending_previous_expiry").remove("billing_pending_ref").apply()
        _ui.update { it.copy(billingPending = false) }
    }

    private fun confirmPendingPayment(previousExpiry: Long) {
        if (paymentConfirmJob?.isActive == true) return
        paymentConfirmJob = viewModelScope.launch {
            var delayMs = 3_000L
            val deadline = System.currentTimeMillis() + 2 * 60_000L
            while (System.currentTimeMillis() < deadline && auth.signedIn && prefs.getLong("billing_pending_at", 0L) > 0L) {
                kotlinx.coroutines.delay(delayMs)
                val st = billing.status() ?: break
                val seen = maxOf(st.serverTime, proCache.read()?.serverTime ?: 0L)
                proCache.save(if (st.active) st.expiresAt else 0L, st.plan?.name, seen, st.usdNgnRate)
                if (st.active && st.expiresAt > previousExpiry) {
                    proCache.save(st.expiresAt, st.plan?.name, seen, st.usdNgnRate)
                    applyPro(st.expiresAt, st.plan?.name)
                    clearPendingPayment()
                    notify("Payment confirmed. Onion Pro is now active.")
                    return@launch
                }
                delayMs = (delayMs * 1.5).toLong().coerceAtMost(10_000L)
            }
        }
    }

    fun signIn(activity: Activity) {
        if (_ui.value.accountBusy) return
        _ui.update { it.copy(accountBusy = true) }
        viewModelScope.launch {
            val result = runCatching { auth.signIn(activity) }.getOrElse { AuthRepo.SignIn.Failed("${it.javaClass.simpleName}: ${it.message}") }
            when (val r = result) {
                is AuthRepo.SignIn.Ok -> { _ui.update { it.copy(userEmail = r.email, planKnown = false) }; ack("Signed in as ${r.email}"); refreshPro() }
                AuthRepo.SignIn.Cancelled -> {}
                is AuthRepo.SignIn.Failed -> _ui.update { it.copy(signInError = r.reason) }
            }
            _ui.update { it.copy(accountBusy = false) }
        }
    }

    fun signOut(activity: Activity?) {
        viewModelScope.launch {
            auth.signOut(activity)
            proCache.clear()
            clearPendingPayment()
            _ui.update { it.copy(userEmail = null, planKnown = true, proPlan = null, proExpiresAt = 0L) }
            ack("Signed out")
        }
    }

    /** Creates a one-order ticket for the native Onion payment sheet; no browser is launched. */
    suspend fun prepareNativeCheckout(plan: PlanId, currency: String): Result<com.dfox.onion.account.BillingApi.Checkout> {
        if (!auth.signedIn) return Result.failure(IllegalStateException("Sign in first to buy Onion Pro"))
        val status = billing.status() ?: return Result.failure(IllegalStateException("Payment not started: couldn't verify your Pro status. ${billing.lastError}"))
        return billing.checkout(plan, currency)
    }

    /** Submits a native-sheet payment step using the signed, single-order ticket. */
    suspend fun chargeNativePayment(ticket: String, payload: org.json.JSONObject): Result<org.json.JSONObject> =
        billing.charge(ticket, payload)

    /** Starts the same server-authoritative pending-payment reconciliation used by hosted checkout. */
    fun nativePaymentPending(reference: String?, previousExpiry: Long = _ui.value.proExpiresAt) {
        prefs.edit().putLong("billing_pending_at", System.currentTimeMillis())
            .putString("billing_pending_plan", "native")
            .putLong("billing_pending_previous_expiry", previousExpiry)
            .putString("billing_pending_ref", reference.orEmpty()).apply()
        _ui.update { it.copy(billingPending = true) }
        refreshPro()
    }

    /** Opens the hosted checkout in the browser; Pro turns on when the server confirms the payment (see [refreshPro] on resume). */
    fun buy(plan: PlanId, activity: Activity, currency: String = "USD") {
        if (!auth.signedIn) { signIn(activity); return }
        if (_ui.value.accountBusy) return
        _ui.update { it.copy(accountBusy = true) }
        viewModelScope.launch {
            val before = billing.status()
            if (before == null) {
                _ui.update { it.copy(signInError = "Payment not started: your Pro status couldn't be checked.\n\n${billing.lastError}") }
                _ui.update { it.copy(accountBusy = false) }
                return@launch
            }
            val previousExpiry = if (before.active) before.expiresAt else 0L
            billing.checkout(plan, currency)
                .onSuccess { checkout ->
                    prefs.edit().putLong("billing_pending_at", System.currentTimeMillis())
                        .putString("billing_pending_plan", plan.name).putLong("billing_pending_previous_expiry", previousExpiry)
                        .putString("billing_pending_ref", checkout.reference).apply()
                    _ui.update { it.copy(billingPending = true) }
                    runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(checkout.url))) }
                        .onFailure { clearPendingPayment(); notify("No browser available to open checkout") }
                }
                .onFailure { notify(it.message ?: "Couldn't start checkout") }
            _ui.update { it.copy(accountBusy = false) }
        }
    }

    fun deleteAccount(activity: Activity?) {
        if (_ui.value.accountBusy) return
        if (!billing.configured) { notify("Configure the Onion billing API URL before deleting this account."); return }
        _ui.update { it.copy(accountBusy = true) }
        viewModelScope.launch {
            val ok = auth.deleteAccount(billing.base)
            if (ok) { auth.signOut(activity); proCache.clear(); clearPendingPayment(); _ui.update { it.copy(userEmail = null, planKnown = true, proPlan = null, proExpiresAt = 0L, billingTransactions = emptyList(), billingHistoryAvailable = false) }; notify("Account deleted") }
            else notify("Couldn't delete the account — check your connection and try again")
            _ui.update { it.copy(accountBusy = false) }
        }
    }

    fun exportOnion(pid: String) {
        val p = project(pid) ?: return
        if (p.tracks.none { it.audioFile != null }) { notify("Nothing to archive yet — add a track first"); return }
        viewModelScope.launch {
            showProcessing("Exporting project…", "Packing tracks into a .onion file")
            val f = try { withContext(Dispatchers.IO) { runCatching { OnionArchive.export(p, store.exportDir()) }.getOrNull() } } finally { hideProcessing() }
            if (f == null) notify("Archive export failed — check free storage") else { notify("Archived ${f.name}"); shareFile(f, "application/octet-stream") }
        }
    }

    /** Restores a .onion archive as a new project and returns its id through [onDone] (null on failure). */
    fun importDfox(uri: Uri, onDone: (String?) -> Unit) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            if (!_ui.value.planKnown) { notify(CHECKING_PLAN_MESSAGE); onDone(null); return@launch }
            notify("Opening archive…")
            val pid = uid()
            val result = withContext(Dispatchers.IO) { runCatching { OnionArchive.import(ctx, uri, store.audioDir(pid), pid, isProPlan()) } }
            val imported = result.getOrNull()
            if (imported == null) withContext(Dispatchers.IO) { File(ctx.filesDir, "audio/$pid").deleteRecursively() }
            when {
                result.isFailure -> { notify("Couldn't open this archive"); onDone(null) }
                imported == null -> { notify("That isn't a valid Onion archive"); onDone(null) }
                else -> {
                    commit(imported.project)
                    val skipped = imported.skippedTracks
                    notify(if (skipped == 0) "Restored “${imported.project.name}”"
                        else "Restored “${imported.project.name}”. $skipped track${if (skipped > 1) "s were" else " was"} left out: this plan allows ${if (isProPlan()) "up to $PRO_LAYER_LIMIT layers" else "one beat and one layer"}")
                    onDone(imported.project.id)
                }
            }
        }
    }

    private fun shareFile(f: File, mime: String) {
        val app = getApplication<Application>()
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", f)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        app.startActivity(Intent.createChooser(send, "Share mix").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onCleared() {
        // viewModelScope is cancelled by now. Hand only the projects with unsaved edits to an app-lifetime IO scope: nothing blocks the
        // main thread (no ANR), and the writes are small atomic renames that finish even though this ViewModel is gone.
        saveJobs.values.forEach { it.cancel() }
        val pending = dirty.keys.mapNotNull { id -> project(id) }
        dirty.clear()
        if (pending.isNotEmpty()) flushScope.launch { pending.forEach { p -> runCatching { store.save(p) } } }
        audioManager.unregisterAudioDeviceCallback(deviceCb)
        previewPlayer.release()
        resultPlayer.release()
        session.release()
        engine.stop()   // the engine and any running export belong to the app and keep going
    }
}
