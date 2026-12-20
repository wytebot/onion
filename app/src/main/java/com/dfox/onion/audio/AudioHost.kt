package com.dfox.onion.audio

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.dfox.onion.export.ExportHub
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * App-wide owner of the audio engine. It lives as long as the process, not the Activity, so a background export
 * (ExportService) and the screen that started it share one engine.
 *
 * Lock order is always [renderLock] then [outputLock]. Renders hold renderLock while they use the native engine, so
 * the output can only be released between renders.
 *
 * Battery: when the app stops and nothing needs audio (no playback, recording or export), the native output is
 * released. It comes back on the next start, or before the next render, whichever happens first.
 */
object AudioHost {
    val engine: SwitchingAudioEngine = SwitchingAudioEngine()
    /** Held while a preview or export renders, so the native engine can't be swapped out underneath it. */
    val renderLock = Mutex()
    private val outputLock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile var nativeOk = false
        private set
    /** Output rate of the native engine. Offline renders use it so their WAV mapping matches live playback. */
    @Volatile var outputRate = 0
        private set
    @Volatile private var outputSuspended = false
    private val ready = CompletableDeferred<Unit>()
    private var started = false

    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch {
            try {
                val native = OboeAudioEngine.create()
                withContext(Dispatchers.Main.immediate) { engine.install(native ?: StubAudioEngine()) }
                nativeOk = native != null
                outputRate = native?.sampleRate() ?: outputRate
            } finally {
                ready.complete(Unit)
            }
        }
        // Must be called on the main thread; start() is called from the view model, which is.
        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> scope.launch { ensureOutput() }
                Lifecycle.Event.ON_STOP -> scope.launch { engine.stopMonitor(); suspendOutputIfIdle() }   // the mic is never left open in the background
                else -> Unit
            }
        })
    }

    /** Suspends until the engine is installed (native or stub). */
    suspend fun awaitReady() {
        withContext(Dispatchers.Main.immediate) { start() }   // start() registers a lifecycle observer, which must be on main
        ready.await()
    }

    /** Rate for offline renders: the live output rate once known, otherwise 48 kHz. */
    suspend fun offlineRate(): Int {
        awaitReady()
        return outputRate.takeIf { it > 0 } ?: 48000
    }

    /** Brings the native output back if it was released. */
    suspend fun ensureOutput() {
        awaitReady()
        outputLock.withLock {
            if (!outputSuspended) return
            val native = withContext(Dispatchers.IO) { OboeAudioEngine.create() }
            withContext(Dispatchers.Main.immediate) { engine.install(native ?: StubAudioEngine()) }   // reloads the last project too
            nativeOk = native != null
            outputRate = native?.sampleRate() ?: outputRate
            outputSuspended = false
        }
    }

    /** Releases the native output when nothing needs it. Waits for any render to finish first. */
    private suspend fun suspendOutputIfIdle() {
        if (!ready.isCompleted) return
        renderLock.withLock {
            val s = engine.state.value
            if (s.playing || s.recording || ExportHub.jobs.value.any { it.active }) return
            outputLock.withLock {
                if (outputSuspended) return
                withContext(Dispatchers.Main.immediate) { engine.install(StubAudioEngine()) }   // releases the native engine
                outputSuspended = true
            }
        }
    }
}
