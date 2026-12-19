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
import kotlinx.coroutines.sync.withLock
import com.dfox.onion.audio.PreviewPlayer
import com.dfox.onion.audio.RenderedPreview
import com.dfox.onion.audio.renderKey
import com.dfox.onion.audio.mixMime
import androidx.core.content.FileProvider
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
import androidx.lifecycle.viewModelScope
import com.dfox.onion.audio.AudioEngine
import com.dfox.onion.audio.AudioImporter
import com.dfox.onion.audio.OboeAudioEngine
import com.dfox.onion.audio.EngineState
import com.dfox.onion.audio.StubAudioEngine
import com.dfox.onion.audio.SwitchingAudioEngine
import com.dfox.onion.data.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class UiState(
    val loaded: Boolean = false,
    val projects: List<Project> = emptyList(),
    val query: String = "",
    val selectedTrackId: String? = null,
    val armedTrackId: String? = null,
    val message: String? = null,
    val hapticsOn: Boolean = true,
    val metronomeOn: Boolean = false,
    val monitorOn: Boolean = false,
    /** Signed-in Google account (milestone 3). Null = signed out. */
    val userEmail: String? = null,
    val proPlan: PlanId? = null,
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

/** Outlives any ViewModel: the last unsaved edits are written from here when a ViewModel is cleared (see onCleared). */
private val flushScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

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
    private val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val deviceCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = enforceMonitorRoute()
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = enforceMonitorRoute()

        /** Monitoring must stay on a wired/USB route: unplugging, or Bluetooth taking over, turns it off at once. */
        private fun enforceMonitorRoute() {
            if (!_ui.value.monitorOn) return
            val why = Headphones.monitorBlockReason(audioManager) ?: return
            _ui.update { it.copy(monitorOn = false) }
            engine.setMonitor(false)
            notify("Input monitoring turned off. " + why)
        }
    }

    // ---------- audio focus, unplug and lost-microphone handling (item 9) ----------
    private var recordingPid: String? = null
    private var resumeAfterFocus = false
    private val session = StudioAudioSession(app, object : StudioAudioSession.Listener {
        override fun onFocusLost(transient: Boolean) {
            if (interruptRecording("Another app took the audio")) return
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
            engine.state.map { it.playing || it.recording }.distinctUntilChanged().collect { active ->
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
        ExportHub.init(app)
        CrashGuard.install(app) { _ui.value.projects }
        viewModelScope.launch { ExportHub.jobs.collect { onExportJobs(it) } }
        if (ExportHub.hasQueued()) ExportService.start(app)   // resume anything interrupted by the last shutdown
        if (auth.signedIn) {
            _ui.update { it.copy(userEmail = auth.email) }
            proCache.read()?.let { cached ->
                _ui.update { it.copy(usdNgnRate = cached.usdNgnRate) }
                applyPro(cached.expiresAt, cached.plan)
            }
            refreshPro()
        }
        audioManager.registerAudioDeviceCallback(deviceCb, Handler(Looper.getMainLooper()))
        if (prefs.contains("latency_ms")) {
            val ms = prefs.getFloat("latency_ms", -1f).takeIf { it >= 0f }
            _ui.update { it.copy(latencyMs = ms) }
            engine.setLatencyMs(ms)
        }
        viewModelScope.launch {
            val list = store.loadAll()
            _ui.update { it.copy(projects = list, loaded = true) }
            if (CrashGuard.consumeCrashNotice(getApplication())) notify("Onion closed unexpectedly last time. Your projects were saved.")
            onExportJobs(ExportHub.jobs.value)
        }
    }

    fun project(id: String?): Project? = _ui.value.projects.firstOrNull { it.id == id }
    fun notify(msg: String?) = _ui.update { it.copy(message = msg) }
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
        _ui.update { it.copy(monitorOn = turnOn) }
        engine.setMonitor(turnOn)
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
            store.save(project(updated.id) ?: updated)
            if (dirty[updated.id] == version) dirty.remove(updated.id)   // a newer edit during the write keeps its own mark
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
    fun duplicate(id: String) = project(id)?.let { commit(it.copy(id = uid(), name = "${it.name} copy", finished = false, mixFile = null)) }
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
    fun setKey(id: String, key: String, scale: String) = edit(id) { it.copy(musicalKey = key, scale = scale) }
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

    fun addTrack(pid: String, name: String, kind: TrackKind, durationSec: Float = 0f, file: String? = null): String? {
        val p = project(pid) ?: return null
        val t = Track(name = name, kind = kind, colorIndex = p.tracks.size % 6, durationSec = durationSec, audioFile = file)
        commit(p.copy(tracks = p.tracks + t))
        _ui.update { it.copy(selectedTrackId = t.id) }
        return t.id
    }
    fun importAudio(pid: String, uri: Uri, asBeat: Boolean) {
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
                withContext(Dispatchers.IO) { runCatching { AudioImporter.toWav(ctx, uri, dest) } }
                    .onSuccess { dur ->
                        addTrack(pid, name, if (asBeat) TrackKind.Beat else TrackKind.Vocal, dur, dest.absolutePath)
                    }
                    .onFailure { dest.delete(); notify("Couldn't read that audio file") }
            } finally {
                hideProcessing()
            }
        }
    }
    fun removeTrack(pid: String, tid: String) = edit(pid, touch = true) { p -> p.copy(tracks = p.tracks.filterNot { it.id == tid }) }
    fun renameTrack(pid: String, tid: String, name: String) = editTrack(pid, tid) { it.copy(name = name.trim().ifEmpty { it.name }) }
    fun setVolume(pid: String, tid: String, v: Float) = editTrack(pid, tid) { it.copy(volume = v.coerceIn(0f, 1.5f)) }
    /** Live mixer slider updates share the snapshot created at the start of the gesture. */
    fun setVolumeLive(pid: String, tid: String, v: Float) {
        val p = project(pid) ?: return
        val updated = p.copy(tracks = p.tracks.map { if (it.id == tid) it.copy(volume = v.coerceIn(0f, 1.5f)) else it })
        commit(updated, touch = false, recordHistory = false)
    }
    fun setPan(pid: String, tid: String, v: Float) = editTrack(pid, tid) { it.copy(pan = v.coerceIn(-1f, 1f)) }
    /** Live pan slider updates share the snapshot created at the start of the gesture (see [beginClipEditHistory]). */
    fun setPanLive(pid: String, tid: String, v: Float) {
        val p = project(pid) ?: return
        commit(p.copy(tracks = p.tracks.map { if (it.id == tid) it.copy(pan = v.coerceIn(-1f, 1f)) else it }), touch = false, recordHistory = false)
    }
    fun toggleMute(pid: String, tid: String) = editTrack(pid, tid) { it.copy(muted = !it.muted) }
    fun toggleSolo(pid: String, tid: String) = editTrack(pid, tid) { it.copy(solo = !it.solo) }
    fun setOffset(pid: String, tid: String, ms: Int) = editTrack(pid, tid) { it.copy(offsetMs = ms.coerceIn(-2000, 2000)) }
    fun nudgeOffset(pid: String, tid: String, deltaMs: Int) = editTrack(pid, tid) { it.copy(offsetMs = (it.offsetMs + deltaMs).coerceIn(-2000, 2000)) }
    /** Timeline move (lift-and-drag, Snap to start, Time Shift): one undo step, any position on the timeline. */
    fun setClipOffset(pid: String, tid: String, ms: Int) = editTrack(pid, tid) { it.copy(offsetMs = ms.coerceIn(-2000, 600_000)) }
    /** Timeline crop: trim in/out and the matching start position change together, so the audio stays where it was. One undo step. */
    fun cropClip(pid: String, tid: String, trimStartMs: Int, trimEndMs: Int, offsetMs: Int) = editTrack(pid, tid) { t ->
        val maxMs = (t.durationSec * 1000).toInt().coerceAtLeast(0)
        val s = trimStartMs.coerceIn(0, maxMs)
        val e = trimEndMs.coerceIn(0, (maxMs - s - 10).coerceAtLeast(0))
        val avail = (maxMs - s - e).coerceAtLeast(0)
        val fi = t.fadeInMs.coerceIn(0, avail)
        t.copy(trimStartMs = s, trimEndMs = e, offsetMs = offsetMs.coerceIn(-2000, 600_000), fadeInMs = fi, fadeOutMs = t.fadeOutMs.coerceIn(0, (avail - fi).coerceAtLeast(0)))
    }
    /** Copy + Paste at playhead: a copy of the clip as a new layer starting at [atMs]. */
    fun pasteTrackAt(pid: String, sourceTid: String, atMs: Int) = edit(pid, touch = true) { p ->
        val t = p.tracks.firstOrNull { it.id == sourceTid } ?: return@edit p
        p.copy(tracks = p.tracks + t.copy(id = uid(), name = "${t.name} copy", offsetMs = atMs.coerceIn(-2000, 600_000), createdAt = System.currentTimeMillis()))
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
    fun setClipFadesLive(pid: String, tid: String, fadeInMs: Int, fadeOutMs: Int) {
        val p = project(pid) ?: return
        val updated = p.copy(tracks = p.tracks.map { t ->
            if (t.id != tid) t else {
                val maxMs = (t.durationSec * 1000).toInt().coerceAtLeast(0)
                val start = t.trimStartMs.coerceIn(0, maxMs)
                val end = t.trimEndMs.coerceIn(0, (maxMs - start).coerceAtLeast(0))
                val available = (maxMs - start - end).coerceAtLeast(0)
                val fi = fadeInMs.coerceIn(0, minOf(2000, available))
                val fo = fadeOutMs.coerceIn(0, minOf(2000, (available - fi).coerceAtLeast(0)))
                t.copy(fadeInMs = fi, fadeOutMs = fo)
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
    fun splitTrack(pid: String, tid: String) = edit(pid, touch = true) { p ->
        val t = p.tracks.firstOrNull { it.id == tid } ?: return@edit p
        val available = (t.durationSec * 1000).toInt() - t.trimStartMs - t.trimEndMs
        if (available < 1000) return@edit p
        val cut = available / 2
        val left = t.copy(trimEndMs = t.trimEndMs + available - cut, fadeOutMs = 0)
        val right = t.copy(id = uid(), name = "${t.name} (part 2)", offsetMs = t.offsetMs + cut, trimStartMs = t.trimStartMs + cut, fadeInMs = 0, createdAt = System.currentTimeMillis())
        p.copy(tracks = p.tracks.flatMap { if (it.id == tid) listOf(left, right) else listOf(it) })
    }
    fun moveTrack(pid: String, tid: String, direction: Int) = edit(pid, touch = true) { p ->
        val i = p.tracks.indexOfFirst { it.id == tid }; val j = (i + direction).coerceIn(0, p.tracks.lastIndex)
        if (i < 0 || i == j) p else p.copy(tracks = p.tracks.toMutableList().also { val v = it.removeAt(i); it.add(j, v) })
    }
    fun mergeSplitPart(pid: String, tid: String) {
        val p = project(pid) ?: return
        val i = p.tracks.indexOfFirst { it.id == tid }
        if (i < 0 || i >= p.tracks.lastIndex) { notify("No following split part to merge"); return }
        val a = p.tracks[i]; val b = p.tracks[i + 1]
        val aLen = (a.durationSec * 1000).toInt() - a.trimStartMs - a.trimEndMs
        val adjacent = a.audioFile != null && a.audioFile == b.audioFile && b.offsetMs == a.offsetMs + aLen
        if (!adjacent) { notify("The next track is not the matching adjacent split part"); return }
        val merged = a.copy(trimEndMs = b.trimEndMs, fadeOutMs = b.fadeOutMs)
        commit(p.copy(tracks = p.tracks.filterNot { it.id == b.id }.map { if (it.id == a.id) merged else it }))
        ack("Split clips merged")
    }
    fun setAutomation(pid: String, tid: String, enabled: Boolean? = null, start: Float? = null, end: Float? = null) = editTrack(pid, tid) { t ->
        t.copy(automationEnabled = enabled ?: t.automationEnabled, automationStartVolume = (start ?: t.automationStartVolume).coerceIn(0f, 1.5f), automationEndVolume = (end ?: t.automationEndVolume).coerceIn(0f, 1.5f))
    }
    fun arm(tid: String?) = _ui.update { it.copy(armedTrackId = if (it.armedTrackId == tid) null else tid) }
    fun duplicateTrack(pid: String, tid: String) = edit(pid, touch = true) { p ->
        val t = p.tracks.firstOrNull { it.id == tid } ?: return@edit p
        p.copy(tracks = p.tracks + t.copy(id = uid(), name = "${t.name} copy", createdAt = System.currentTimeMillis()))
    }

    // ---------- effects ----------
    fun toggleEffect(pid: String, tid: String, key: String) = editTrack(pid, tid) { t ->
        val cur = t.effects[key] ?: EffectState()
        t.copy(effects = t.effects + (key to cur.copy(enabled = !cur.enabled)))
    }
    fun setEffectAmount(pid: String, tid: String, key: String, amount: Int) = editTrack(pid, tid) { t ->
        val cur = t.effects[key] ?: EffectState()
        t.copy(effects = t.effects + (key to cur.copy(enabled = true, amount = amount.coerceIn(0, 100))))   // the preset stays selected: it decides the character, Amount only its strength
    }
    fun applyPreset(pid: String, tid: String, key: String, preset: String) = editTrack(pid, tid) { t ->
        val cur = t.effects[key] ?: EffectState()
        t.copy(effects = t.effects + (key to cur.copy(enabled = true, preset = preset, amount = (PRESET_AMOUNT[preset] ?: cur.amount).coerceIn(0, 100))))
    }
    fun setEffectMix(pid: String, tid: String, key: String, mix: Int) = editTrack(pid, tid) { t ->
        val cur = t.effects[key] ?: EffectState()
        t.copy(effects = t.effects + (key to cur.copy(enabled = true, mix = mix.coerceIn(0, 100))))
    }
    fun applyPhoneProCard(pid: String, tid: String, card: PhoneProCard) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Premium vocal cards are for vocal tracks"); return }
        val tuneStrength = card.tuneStrength
        if (tuneStrength != null) {
            replaceVocalFile(pid, tid, card.name, { src, dst ->
                val pr = project(pid) ?: return@replaceVocalFile false
                NativeBridge.nVocal(src.absolutePath, dst.absolutePath, 1, pr.musicalKey.replace('♯', '#'), pr.scale, tuneStrength, 18f, 0f, 0, 0, false)
            })
        } else {
            val cardId = "card:${premiumSlug(card.name)}"
            editTrack(pid, tid) { track ->
                val fx = track.effects.toMutableMap()
                card.levels.forEach { (key, amount) ->
                    val old = fx[key] ?: EffectState()
                    fx[key] = old.copy(enabled = true, amount = amount, preset = card.presets[key] ?: old.preset, mix = card.mixes[key] ?: old.mix)
                }
                if (card.autoPan) fx["autopan"] = EffectState(true, 100, card.presets["autopan"] ?: "Smooth sweep", 100)
                track.copy(effects = fx, pan = card.pan ?: if (card.autoPan) 0f else track.pan).withPremium(cardId, card.name, PremiumKind.Chain)
            }
            ack("${card.name} applied · Pro preview")
        }
    }

    fun applyGenre(pid: String, tid: String, preset: GenrePreset) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Genre presets are for voice tracks, not the beat"); return }
        editTrack(pid, tid) { it.copy(effects = applyGenrePreset(it.effects, preset)) }
        ack("${preset.name} applied")
    }
    fun resetTrackEffects(pid: String, tid: String) = editTrack(pid, tid) { it.copy(effects = emptyMap(), volume = 1f, pan = 0f) }
    fun resetAllTracks(pid: String) = edit(pid) { p -> p.copy(tracks = p.tracks.map { it.copy(effects = emptyMap(), volume = 1f, pan = 0f) }) }

    // ---------- saved settings ----------
    fun saveAllSettings(pid: String) = edit(pid) { p ->
        val snaps = p.tracks.map { SavedSetting(trackId = it.id, trackName = it.name, volume = it.volume, pan = it.pan, effects = it.effects) }
        p.copy(savedSettings = (snaps + p.savedSettings).take(60))
    }
    fun restoreSetting(pid: String, s: SavedSetting) = editTrack(pid, s.trackId) { it.copy(volume = s.volume, pan = s.pan, effects = s.effects) }
    fun deleteSetting(pid: String, id: String) = edit(pid) { p -> p.copy(savedSettings = p.savedSettings.filterNot { it.id == id }) }

    // ---------- recording / transport ----------
    private var stoppingRecording = false
    private var startingRecording = false
    private var cancelRecordStart = false
    fun toggleRecord(pid: String) {
        if (engine.state.value.recording) {
            // Finalising WAV flushes and joins the disk-writer thread. Never do that on the UI thread.
            stopAndCommitRecording(pid, null)
        } else {
            if (startingRecording || stoppingRecording) return
            if (!focusOrNotify()) return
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
            viewModelScope.launch {
                // Opening Android's input stream can block while the audio route is negotiated.
                val started = withContext(Dispatchers.IO) { engine.startRecording(store.audioDir(pid), _ui.value.monitorOn && hp) }
                startingRecording = false
                if (!started) { cancelRecordStart = false; if (!engine.state.value.playing) session.release(); notify("Couldn't open the microphone") }
                else if (cancelRecordStart) {
                    cancelRecordStart = false
                    val take = withContext(Dispatchers.IO) { engine.stopRecording() }
                    if (take.file != null) commitTake(pid, take)
                    ack("Recording saved")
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
        }
    }
    /** A finished take goes onto the armed layer (empty, or re-recorded; Undo brings the old take back), otherwise onto a new vocal layer. */
    private fun commitTake(pid: String, take: com.dfox.onion.audio.RecordedTake) {
        val file = take.file ?: return
        if (project(pid) == null) { File(file).delete(); return }   // the project was deleted while this take was being recorded
        val armed = _ui.value.armedTrackId
        val target = project(pid)?.tracks?.firstOrNull { it.id == armed && it.kind != TrackKind.Beat }
        if (target != null) {
            editTrack(pid, target.id) { it.copy(audioFile = file, durationSec = take.durationSec, sourceFile = null, trimStartMs = 0, trimEndMs = 0, fadeInMs = 0, fadeOutMs = 0, premiumUses = emptyList()) }
            _ui.update { it.copy(armedTrackId = null, selectedTrackId = target.id) }
            return
        }
        val n = (project(pid)?.tracks?.count { it.kind == TrackKind.Vocal } ?: 0) + 1
        addTrack(pid, "Vocal $n", TrackKind.Vocal, take.durationSec, file)
    }
    /** Stop button / leaving the Studio: a running recording is finished and kept as a take, never silently dropped. */
    fun stopAll(pid: String) {
        resumeAfterFocus = false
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
        if (_ui.value.previewPlaying) { stopPreview(); return }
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
            val started = previewPlayer.play(file)
            _ui.update { it.copy(previewPlaying = started) }
            if (!started) notify("Couldn't play the rendered preview")
        }
    }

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

    private fun enqueueExport(pid: String, format: String, destination: Uri?, stems: Boolean, publish: Boolean = false) {
        val p = project(pid) ?: return
        if (engine.state.value.recording) { notify("Stop recording before exporting"); return }
        if (p.tracks.none { it.audioFile != null }) { notify("Nothing to export yet — record or import a track first"); return }
        if (stems && audibleStemTracks(p.tracks).isEmpty()) { notify("No audible tracks to export. Unmute a track or check solo."); return }
        if (format == "mp3" && !Mp3Encoder.available) { notify("MP3 isn't included in this build. Choose WAV or M4A."); return }
        stopPreview()
        viewModelScope.launch {
            showProcessing(if (stems) "Exporting stems…" else "Exporting your mix…", "Getting ready", backgroundable = true)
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
                withContext(Dispatchers.IO) { store.save(p) }
                val toStore = publish && destination == null && MediaStorePublisher.available
                val job = ExportJob(
                    id = uid(), projectId = pid, projectName = p.name,
                    format = when (format) { "wav" -> "wav"; "mp3" -> "mp3"; else -> "m4a" }, stems = stems,
                    state = JobState.Queued, createdAt = System.currentTimeMillis(), publish = toStore,
                )
                ExportHub.add(job)
                watchedExportJob = job.id   // after add: an earlier queue update must not read the missing job as "finished"
                if (destination != null) pendingSaveUri[job.id] = destination else if (toStore) pendingPublishNotice.add(job.id) else pendingShare.add(job.id)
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
            notify(if (copied) "Saved ${f.name} to your device" else "Couldn't save to that location. Try another folder, or share it.")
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
                    if (w != null && w.state == JobState.Ready && w.file != null) _exportResult.value = w.id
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
            if (job.state == JobState.Ready && pendingPublishNotice.remove(job.id)) {
                notify(if (job.savedUri != null) "Saved to ${PublishNames.placeLabel(job.stems)}: ${PublishNames.displayName(job.projectName, job.format, job.stems)}"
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
                notify(if (copied) "Saved ${f.name} to your device" else "Couldn't save to that location. Try another folder, or share it from Review.")
            }
        }
    }

    // ---------- vocal polish & choir ----------
    @Volatile private var vocalCancelRequested = false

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
        _ui.update { it.copy(vocalBusy = null, vocalProgress = null) }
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
            val dur = DfoxArchive.wavDurationSec(dst) ?: t.durationSec
            if (current != base) current.delete()
            editTrack(pid, tid) { it.copy(audioFile = dst.absolutePath, sourceFile = base.absolutePath, durationSec = dur) }
            endVocalJob(poller)
            ack("Vocal polished")
        }
    }

    // Pro operations are previewable for free, matching the web app. Each use is recorded on the track in the premium
    // manifest (see PremiumManifest.kt); export checks the manifest and then server-verified Pro.

    private fun replaceVocalFile(pid: String, tid: String, label: String, processor: suspend (File, File) -> Boolean, premium: Boolean = true) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Choose a vocal track first"); return }
        val current = t.audioFile?.let(::File)?.takeIf { it.isFile } ?: run { notify("This track has no recorded audio"); return }
        if (_ui.value.vocalBusy != null || engine.state.value.recording || engine.state.value.playing) { notify("Stop recording or playback before processing"); return }
        val original = t.sourceFile?.let(::File)?.takeIf { it.isFile } ?: current
        // Auto Clean always starts from the untouched take to avoid accumulating its chain. Other operations continue from the current render.
        val input = if (label == "Auto Clean") original else current
        val poller = beginVocalJob("$label…")
        viewModelScope.launch {
            val dst = File(store.audioDir(pid), "${label.lowercase().replace(' ', '-')}-${uid()}.wav")
            val ok = runCatching { withContext(Dispatchers.Default) { processor(input, dst) } }.getOrDefault(false)
            if (!ok || vocalCancelRequested) {
                dst.delete(); endVocalJob(poller)
                notify(if (vocalCancelRequested) "$label cancelled · original kept" else "$label could not process this take; the original was kept")
                return@launch
            }
            val duration = DfoxArchive.wavDurationSec(dst) ?: t.durationSec
            if (current != original) current.delete()
            editTrack(pid, tid) { tr ->
                val moved = tr.copy(audioFile = dst.absolutePath, sourceFile = original.absolutePath, durationSec = duration)
                if (premium) moved.withPremium("render:${premiumSlug(label)}", label, PremiumKind.Render) else moved
            }
            endVocalJob(poller)
            ack("$label complete · original is recoverable")
        }
    }

    /** Native Auto Clean: one float pass (de-clip, spectral denoise, plosive/breath repair, phone-mic fix, level rider, loudness), then key-aware tuning. */
    fun autoClean(pid: String, tid: String) {
        val selected = project(pid)?.tracks?.firstOrNull { it.id == tid }
        if (selected?.audioFile == null || selected.kind == TrackKind.Beat) { notify("Select a recorded vocal first"); return }
        replaceVocalFile(pid, tid, "Auto Clean", { src, dst ->
            // One native call, float from the first stage to the last; the only 16-bit write is the final file.
            val pr = project(pid)
            NativeBridge.nVocal(src.absolutePath, dst.absolutePath, 13, (pr?.musicalKey ?: "C").replace('♯', '#'), pr?.scale ?: "Major", .75f, .6f, .5f, AUTO_CLEAN_TUNE_STRENGTH, AUTO_CLEAN_RETUNE_MS, false)
        })
        val chain = mapOf("compressor" to EffectState(true, 85, "Heavy", 100), "highpass" to EffectState(true, 45, "Vocal rumble cut", 100),
            "gate" to EffectState(true, 70, "Room noise", 100), "bass" to EffectState(true, 88, "Deep bass", 100),
            "deesser" to EffectState(true, 85, "Strong S control", 100), "saturation" to EffectState(true, 35, "Warm tape", 24),
            "limiter" to EffectState(true, 72, "Transparent peak", 100), "eq" to EffectState(true, 90, "Vocal clarity", 100),
            "transient" to EffectState(true, 82, "Punchy attack", 100))
        editTrack(pid, tid) { it.copy(effects = it.effects + chain) }
    }

    /** Spectral denoise (STFT Wiener gain, noise profile from the take's quietest frames): the native counterpart of the web Denoise Voice Pro tool. */
    fun denoiseVoice(pid: String, tid: String) = replaceVocalFile(pid, tid, "Denoise Voice", { src, dst ->
        NativeBridge.nVocal(src.absolutePath, dst.absolutePath, 6, "", "", .7f, 0f, 0f, 0, 0, false)
    })

    /** Phone-microphone correction: rumble cut, boxiness and harsh-presence dips, air restore. Pro, like the other one-tap repair tools. */
    fun phoneMicFix(pid: String, tid: String) = replaceVocalFile(pid, tid, "Phone Mic Fix", { src, dst ->
        NativeBridge.nVocal(src.absolutePath, dst.absolutePath, 9, "", "", .8f, 0f, 0f, 0, 0, false)
    })

    /** De-clip, then plosive and breath control. */
    fun repairTake(pid: String, tid: String) = replaceVocalFile(pid, tid, "Repair Take", { src, dst ->
        NativeBridge.nVocal(src.absolutePath, dst.absolutePath, 12, "", "", .75f, 0f, 0f, 0, 0, false)   // de-clip + plosive/breath repair in one float pass
    })

    /** Corrects a full vocal take to the project's key and scale, as in the web Auto Key Corrector. */
    fun autoKeyCorrect(pid: String, tid: String) = replaceVocalFile(pid, tid, "Auto Key Corrector", { src, dst ->
        val pr = project(pid) ?: return@replaceVocalFile false
        NativeBridge.nVocal(src.absolutePath, dst.absolutePath, 1, pr.musicalKey.replace('♯', '#'), pr.scale, 1f, 18f, 0f, 0, 0, false)
    })

    /** Free phone workflow: stronger native leveling/peak control. */
    fun autoLevel(pid: String, tid: String) = replaceVocalFile(pid, tid, "Auto Level", { src, dst ->
        NativeBridge.nVocal(src.absolutePath, dst.absolutePath, 10, "", "", .85f, 0f, 0f, 0, 0, false)
    }, premium = false)

    fun revertPolish(pid: String, tid: String) {
        val t = project(pid)?.tracks?.firstOrNull { it.id == tid } ?: return
        val orig = t.sourceFile?.let(::File)?.takeIf { it.isFile } ?: return
        val polished = t.audioFile?.let(::File)
        editTrack(pid, tid) { it.copy(audioFile = orig.absolutePath, sourceFile = null, durationSec = DfoxArchive.wavDurationSec(orig) ?: it.durationSec) }
        if (polished != null && polished != orig) polished.delete()
        ack("Original take restored")
    }

    /** Builds [count] harmony voices from a vocal take; each becomes its own choir track, time-locked to the original. */
    fun makeChoir(pid: String, tid: String, count: Int, inKey: Boolean) {
        val p = project(pid) ?: return
        val t = p.tracks.firstOrNull { it.id == tid } ?: return
        if (t.kind == TrackKind.Beat) { notify("Select a vocal take first"); return }
        val src = t.audioFile?.let(::File)?.takeIf { it.isFile } ?: run { notify("Select a vocal take first"); return }
        if (_ui.value.vocalBusy != null) return
        val voices = HARMONY_VOICES.take(count.coerceIn(1, HARMONY_VOICES.size))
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
                    name = "${t.name} · ${v.name}", kind = TrackKind.Choir, colorIndex = (i + 1) % 6, durationSec = DfoxArchive.wavDurationSec(dst) ?: t.durationSec, audioFile = dst.absolutePath,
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
        _ui.update { it.copy(proPlan = if (active) PlanId.entries.firstOrNull { p -> p.name.equals(plan, true) } else null, proExpiresAt = if (active) expiresAt else 0L) }
    }

    /** Re-checks Pro with the server (sign-in, app resume, after checkout). A cached grant is display-only offline. */
    fun refreshPro() {
        if (!auth.signedIn) return
        viewModelScope.launch {
            val st = billing.status()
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
            when (val r = auth.signIn(activity)) {
                is AuthRepo.SignIn.Ok -> { _ui.update { it.copy(userEmail = r.email) }; ack("Signed in as ${r.email}"); refreshPro() }
                AuthRepo.SignIn.Cancelled -> {}
                is AuthRepo.SignIn.Failed -> notify(r.reason)
            }
            _ui.update { it.copy(accountBusy = false) }
        }
    }

    fun signOut(activity: Activity?) {
        viewModelScope.launch {
            auth.signOut(activity)
            proCache.clear()
            clearPendingPayment()
            _ui.update { it.copy(userEmail = null, proPlan = null, proExpiresAt = 0L) }
            ack("Signed out")
        }
    }

    /** Opens the hosted checkout in the browser; Pro turns on when the server confirms the payment (see [refreshPro] on resume). */
    fun buy(plan: PlanId, activity: Activity, currency: String = "USD") {
        if (!auth.signedIn) { signIn(activity); return }
        if (_ui.value.accountBusy) return
        _ui.update { it.copy(accountBusy = true) }
        viewModelScope.launch {
            val before = billing.status()
            if (before == null) {
                notify("Connect to the billing server and try again. We couldn't verify your current Pro status.")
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
            if (ok) { auth.signOut(activity); proCache.clear(); clearPendingPayment(); _ui.update { it.copy(userEmail = null, proPlan = null, proExpiresAt = 0L, billingTransactions = emptyList(), billingHistoryAvailable = false) }; notify("Account deleted") }
            else notify("Couldn't delete the account — check your connection and try again")
            _ui.update { it.copy(accountBusy = false) }
        }
    }

    fun exportDfox(pid: String) {
        val p = project(pid) ?: return
        if (p.tracks.none { it.audioFile != null }) { notify("Nothing to archive yet — add a track first"); return }
        viewModelScope.launch {
            showProcessing("Exporting project…", "Packing tracks into a .dfox file")
            val f = try { withContext(Dispatchers.IO) { runCatching { DfoxArchive.export(p, store.exportDir()) }.getOrNull() } } finally { hideProcessing() }
            if (f == null) notify("Archive export failed — check free storage") else { notify("Archived ${f.name}"); shareFile(f, "application/octet-stream") }
        }
    }

    /** Restores a .dfox archive as a new project and returns its id through [onDone] (null on failure). */
    fun importDfox(uri: Uri, onDone: (String?) -> Unit) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            notify("Opening archive…")
            val pid = uid()
            val p = withContext(Dispatchers.IO) { runCatching { DfoxArchive.import(ctx, uri, store.audioDir(pid), pid) }.getOrNull() }
            if (p == null) { withContext(Dispatchers.IO) { File(ctx.filesDir, "audio/$pid").deleteRecursively() }; notify("That isn't a valid Onion archive"); onDone(null) }
            else { commit(p); notify("Restored “${p.name}”"); onDone(p.id) }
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
