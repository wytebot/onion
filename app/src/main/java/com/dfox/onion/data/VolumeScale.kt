package com.dfox.onion.data

import kotlin.math.log10
import kotlin.math.pow

/**
 * Fader range for every layer: -48 dB to +9 dB. The stored [Track.volume] stays a plain linear gain (1.0 = 0 dB), so saved projects
 * and archives are unchanged; only the allowed range and the slider scale moved. The bottom of the slider is silence.
 * Mirrors kFaderMaxLinear in cpp/mixer.h.
 */
object VolumeScale {
    const val MIN_DB = -48f
    const val MAX_DB = 9f
    /** The number shown at the top of every fader. Display only: the gain range stays [MIN_DB]..[MAX_DB]. */
    const val DISPLAY_MAX_DB = 85f
    /** 10^(9/20) */
    const val MAX_LINEAR = 2.8183829f

    /** A track's total gain: layer fader times clip volume, each up to +9 dB. Mirrors kTrackGainMaxLinear in cpp/mixer.h. */
    const val MAX_TRACK_LINEAR = MAX_LINEAR * MAX_LINEAR
    fun effective(layer: Float, clip: Float): Float = (clamp(layer) * clamp(clip)).coerceAtMost(MAX_TRACK_LINEAR)

    fun dbToLinear(db: Float): Float = if (db <= MIN_DB) 0f else 10f.pow(db.coerceAtMost(MAX_DB) / 20f)
    fun linearToDb(v: Float): Float = if (v <= 0f) MIN_DB else (20f * log10(v)).coerceIn(MIN_DB, MAX_DB)
    fun clamp(v: Float): Float = if (v.isNaN()) 1f else v.coerceIn(0f, MAX_LINEAR)
    /** Readout on the 85 dB scale: the top (+9 dB gain) is 85 dB, unchanged level (0 dB gain) is 76 dB, silence is 0 dB. */
    fun label(v: Float): String =
        if (v <= dbToLinear(MIN_DB + 0.05f)) "0 dB" else "%.0f dB".format(linearToDb(v) + (DISPLAY_MAX_DB - MAX_DB))
}
