package com.dfox.onion.data

import kotlin.math.log10
import kotlin.math.pow

/**
 * Fader range for every layer: -48 dB to +18 dB (vocals need the headroom to sit loud over a beat). The stored [Track.volume] stays a plain linear gain (1.0 = 0 dB), so saved projects
 * and archives are unchanged; only the allowed range and the slider scale moved. The bottom of the slider is silence.
 * Mirrors kFaderMaxLinear in cpp/mixer.h.
 */
object VolumeScale {
    const val MIN_DB = -48f
    const val MAX_DB = 18f
    /** The number shown at the top of every fader. Display only: the gain range stays [MIN_DB]..[MAX_DB]. */
    const val DISPLAY_MAX_DB = 94f
    /** 10^(18/20) */
    const val MAX_LINEAR = 7.9432823f

    /** A track's total gain: layer fader times clip volume, each up to +18 dB, so up to +36 dB together. Mirrors kTrackGainMaxLinear in cpp/mixer.h. */
    const val MAX_TRACK_LINEAR = MAX_LINEAR * MAX_LINEAR
    fun effective(layer: Float, clip: Float): Float = (clamp(layer) * clamp(clip)).coerceAtMost(MAX_TRACK_LINEAR)

    fun dbToLinear(db: Float): Float = if (db <= MIN_DB) 0f else 10f.pow(db.coerceAtMost(MAX_DB) / 20f)
    fun linearToDb(v: Float): Float = if (v <= 0f) MIN_DB else (20f * log10(v)).coerceIn(MIN_DB, MAX_DB)
    fun clamp(v: Float): Float = if (v.isNaN()) 1f else v.coerceIn(0f, MAX_LINEAR)
    /** Readout on the 94 dB scale: the top (+18 dB gain) is 94 dB, unchanged level (0 dB gain) is 76 dB, silence is 0 dB. */
    fun label(v: Float): String =
        if (v <= dbToLinear(MIN_DB + 0.05f)) "0 dB" else "%.0f dB".format(linearToDb(v) + (DISPLAY_MAX_DB - MAX_DB))
}
