package com.dfox.onion.audio

/** Thin JNI surface over libonion_audio.so (app/src/main/cpp). Everything here is cheap and non-blocking unless noted. */
object NativeBridge {
    init { System.loadLibrary("onion_audio") }

    external fun nCreate(): Long
    external fun nDestroy(h: Long)
    external fun nInfo(h: Long): String
    external fun nOutputDeviceId(h: Long): Int

    /** Blocking: decodes the WAV into memory. Call off the main thread. */
    external fun nSetTrack(h: Long, id: String, path: String, vol: Float, pan: Float, mute: Boolean, solo: Boolean, offsetMs: Int): Boolean
    /** Measures the loaded track and sets its constant loudness lift toward [targetDb] (gated RMS dBFS). Returns the lift in dB. Call on the loader thread right after nSetTrack. */
    external fun nSetKeyBlend(h: Long, strength: Float, scaleMask: Int)
    external fun nSetBalance(h: Long, id: String, on: Boolean)
    external fun nDetectKey(path: String): Int
    external fun nSetStudioMic(h: Long, id: String, on: Boolean)
    external fun nSetAutoLevel(h: Long, id: String, targetDb: Float): Float
    external fun nUpdateTrack(h: Long, id: String, vol: Float, pan: Float, mute: Boolean, solo: Boolean, offsetMs: Int)
    external fun nSetAutomation(h: Long, id: String, enabled: Boolean, start: Float, end: Float)
    external fun nSetClipEdit(h: Long, id: String, trimStartMs: Int, trimEndMs: Int, fadeInMs: Int, fadeOutMs: Int)
    external fun nRemoveTrack(h: Long, id: String)

    external fun nPlay(h: Long): Boolean
    external fun nPause(h: Long)
    external fun nStop(h: Long)
    external fun nSeek(h: Long, sec: Float)
    external fun nStartRecord(h: Long, path: String, monitor: Boolean, startSec: Float): Boolean
    /** Seconds recorded, or -1 on failure. Joins the disk-writer thread (a few ms). */
    external fun nStopRecord(h: Long): Float

    external fun nPosition(h: Long): Float
    external fun nInputLevel(h: Long): Float
    external fun nIsRunning(h: Long): Boolean
    external fun nSetMetronome(h: Long, on: Boolean, bpm: Int)
    external fun nSetMonitor(h: Long, on: Boolean)
    /** Opens the microphone only to feed the headphones (no take). Blocking: call off the main thread. */
    external fun nSetMonitorShift(h: Long, semitones: Float)
    external fun nSetMonitorTune(h: Long, strength: Float, scaleMask: Int)
    external fun nSetMonitorVolume(h: Long, v: Float)
    external fun nSetSonicProfile(h: Long, profile: Int, strength: Float)
    external fun nStartMonitor(h: Long): Boolean
    external fun nStopMonitor(h: Long)
    external fun nMonitorActive(h: Long): Boolean
    /** Settings for one effect of the live monitor chain (same shaping as nSetFx). */
    external fun nSetMonitorFx(h: Long, key: String, enabled: Boolean, amount: Float, mix: Float, preset: String)
    /** Milliseconds to trim from the head of each take; negative = automatic estimate. */
    external fun nSetLatencyMs(h: Long, ms: Float)
    external fun nSetRouteLatencyMs(h: Long, ms: Float)
    external fun nLastTrimMs(h: Long): Float
    external fun nInputLost(h: Long): Boolean
    /** Blocking ~2.5 s: plays 6 clicks and measures output+input delay in ms, or -1 if it couldn't hear them. Call off the main thread. */
    external fun nCalibrate(h: Long): Float
    external fun nSetFx(h: Long, trackId: String, key: String, enabled: Boolean, amount: Float, mix: Float, preset: String)
    /** Offline vocal tool, blocking. op: 0 polish(a=clean,b=power,c=width) 1 autotune(a=strength,b=retune ms) 2 harmony(i1=degrees,i2=octaves,fixed,a=semitones) 3 pitch shift(a=semitones) 4 speed+pitch(a=rate) 5 adaptive noise reduction(a=strength) 6 spectral denoise(a=strength) 7 de-clip 8 plosive+breath repair(a=amount) 9 phone-mic correction(a=amount) 10 level rider(a=amount) 11 Auto Clean chain(a=denoise,b=phone,c=loudness) 12 Repair Take, de-clip then plosive+breath in one float pass(a=amount) 13 Auto Clean + key-aware tuning in one float pass(a,b,c as 11; key,scale; i1=tune strength 0..100, i2=retune ms). */
    external fun nVocal(src: String, dst: String, op: Int, key: String, scale: String, a: Float, b: Float, c: Float, i1: Int, i2: Int, fixed: Boolean): Boolean
    /** Cancel (true) or re-arm (false) the running [nVocal]. Re-arm before starting a job; the stages that can poll (denoise, Auto Clean) abort within ~50 ms and nothing is written. */
    external fun nVocalCancel(on: Boolean)
    /** 0..1 progress of the running [nVocal], or -1 when its stage can't report (shown as an indeterminate bar). */
    external fun nVocalProgress(): Float
    /** Output sample rate of an open live engine. */
    external fun nSampleRate(h: Long): Int

    /** Offline render context: its own tracks and FX, no audio streams. Independent of the live engine (see offline.h). */
    external fun nOfflineCreate(rate: Int): Long
    external fun nOfflineSetTempo(h: Long, bpm: Int)
    external fun nOfflineDestroy(h: Long)
    external fun nOfflineSetKeyBlend(h: Long, strength: Float, scaleMask: Int)
    external fun nOfflineSetBalance(h: Long, id: String, on: Boolean)
    external fun nOfflineSetStudioMic(h: Long, id: String, on: Boolean)
    external fun nOfflineSetAutoLevel(h: Long, id: String, targetDb: Float): Float
    external fun nOfflineSetTrack(h: Long, id: String, path: String, vol: Float, pan: Float, mute: Boolean, solo: Boolean, offsetMs: Int): Boolean
    external fun nOfflineSetClipEdit(h: Long, id: String, trimStartMs: Int, trimEndMs: Int, fadeInMs: Int, fadeOutMs: Int)
    external fun nOfflineSetAutomation(h: Long, id: String, enabled: Boolean, start: Float, end: Float)
    external fun nOfflineSetFx(h: Long, id: String, key: String, enabled: Boolean, amount: Float, mix: Float, preset: String)
    /** Blocking: renders the whole mix to a stereo 16-bit WAV. Returns seconds, or -1. Call off the main thread. */
    external fun nOfflineRenderMix(h: Long, path: String): Float
    /** Blocking: renders one track alone (full mix length). Returns seconds, or -1. Call off the main thread. */
    external fun nOfflineRenderStem(h: Long, trackId: String, path: String): Float

    /** True when this build of libonion_audio.so contains an MP3 encoder (LAME). */
    external fun nMp3Available(): Boolean
    /** Blocking: encodes one of our 16-bit WAV renders to MP3 at kbps (128, 192, 256 or 320). Call off the main thread. */
    external fun nEncodeMp3(src: String, dst: String, kbps: Int): Boolean
}
