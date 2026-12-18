package com.dfox.onion.audio

/** Thin JNI surface over libonion_audio.so (app/src/main/cpp). Everything here is cheap and non-blocking unless noted. */
object NativeBridge {
    init { System.loadLibrary("onion_audio") }

    external fun nCreate(): Long
    external fun nDestroy(h: Long)
    external fun nInfo(h: Long): String

    /** Blocking: decodes the WAV into memory. Call off the main thread. */
    external fun nSetTrack(h: Long, id: String, path: String, vol: Float, pan: Float, mute: Boolean, solo: Boolean, offsetMs: Int): Boolean
    external fun nUpdateTrack(h: Long, id: String, vol: Float, pan: Float, mute: Boolean, solo: Boolean, offsetMs: Int)
    external fun nSetAutomation(h: Long, id: String, enabled: Boolean, start: Float, end: Float)
    external fun nSetClipEdit(h: Long, id: String, trimStartMs: Int, trimEndMs: Int, fadeInMs: Int, fadeOutMs: Int)
    external fun nRemoveTrack(h: Long, id: String)

    external fun nPlay(h: Long): Boolean
    external fun nPause(h: Long)
    external fun nStop(h: Long)
    external fun nSeek(h: Long, sec: Float)
    external fun nStartRecord(h: Long, path: String, monitor: Boolean): Boolean
    /** Seconds recorded, or -1 on failure. Joins the disk-writer thread (a few ms). */
    external fun nStopRecord(h: Long): Float

    external fun nPosition(h: Long): Float
    external fun nInputLevel(h: Long): Float
    external fun nIsRunning(h: Long): Boolean
    external fun nSetMetronome(h: Long, on: Boolean, bpm: Int)
    external fun nSetMonitor(h: Long, on: Boolean)
    /** Milliseconds to trim from the head of each take; negative = automatic estimate. */
    external fun nSetLatencyMs(h: Long, ms: Float)
    /** Blocking ~2.5 s: plays 6 clicks and measures output+input delay in ms, or -1 if it couldn't hear them. Call off the main thread. */
    external fun nCalibrate(h: Long): Float
    external fun nSetFx(h: Long, trackId: String, key: String, enabled: Boolean, amount: Float, mix: Float, preset: String)
    /** Offline vocal tool, blocking. op: 0 polish(a=clean,b=power,c=width) 1 autotune(a=strength,b=retune ms) 2 harmony(i1=degrees,i2=octaves,fixed,a=semitones) 3 pitch shift(a=semitones) 4 speed+pitch(a=rate) 5 adaptive noise reduction(a=strength) 6 spectral denoise(a=strength) 7 de-clip 8 plosive+breath repair(a=amount) 9 phone-mic correction(a=amount) 10 level rider(a=amount) 11 Auto Clean chain(a=denoise,b=phone,c=loudness). */
    external fun nVocal(src: String, dst: String, op: Int, key: String, scale: String, a: Float, b: Float, c: Float, i1: Int, i2: Int, fixed: Boolean): Boolean
    /** Blocking offline render of every loaded track to a stereo 16-bit WAV. Returns seconds, or -1. Call off the main thread. */
    external fun nExportMix(h: Long, path: String): Float
    /** Blocking offline render of one track alone (full mix length) to a stereo 16-bit WAV. Returns seconds, or -1. Call off the main thread. */
    external fun nExportStem(h: Long, trackId: String, path: String): Float

    /** True when this build of libonion_audio.so contains an MP3 encoder (LAME). */
    external fun nMp3Available(): Boolean
    /** Blocking: encodes one of our 16-bit WAV renders to MP3 at kbps (128, 192, 256 or 320). Call off the main thread. */
    external fun nEncodeMp3(src: String, dst: String, kbps: Int): Boolean
}
