package com.dfox.onion.audio

/** The background pitch blend shared by the live monitor, playback and exports. */
object KeyBlend {
    /** Share of each note's pitch error that is corrected. */
    const val STRENGTH = 0.65f
    @Volatile var enabled = false
    val strength: Float get() = if (enabled) STRENGTH else 0f
    val NOTES = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    /** Bit n set = pitch class n (C = 0) belongs to the key. */
    fun mask(key: String, scale: String): Int {
        val tonic = NOTES.indexOf(key.replace('♯', '#')).coerceAtLeast(0)
        val steps = when (scale) {
            "Minor" -> intArrayOf(0, 2, 3, 5, 7, 8, 10)
            "Harmonic Minor" -> intArrayOf(0, 2, 3, 5, 7, 8, 11)
            "Pentatonic Major" -> intArrayOf(0, 2, 4, 7, 9)
            "Pentatonic Minor" -> intArrayOf(0, 3, 5, 7, 10)
            else -> intArrayOf(0, 2, 4, 5, 7, 9, 11)
        }
        return steps.fold(0) { m, st -> m or (1 shl ((tonic + st) % 12)) }
    }
}
