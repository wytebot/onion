package com.dfox.onion.data

import java.util.UUID

enum class TrackKind { Vocal, Beat, Choir }

/** One effect on one track. `amount` is 0..100, `preset` is the label the user picked (or null for manual). */
data class EffectState(val enabled: Boolean = false, val amount: Int = 50, val preset: String? = null, /** Wet amount in %, null = the effect's own default. */ val mix: Int? = null)

data class Track(
    val id: String = uid(),
    val name: String,
    val kind: TrackKind,
    val colorIndex: Int = 0,
    val durationSec: Float = 0f,
    /** Audio file inside the app's private storage (null until the native engine writes one). */
    val audioFile: String? = null,
    val volume: Float = 1f,
    val pan: Float = 0f,
    val muted: Boolean = false,
    val solo: Boolean = false,
    val offsetMs: Int = 0,
    val effects: Map<String, EffectState> = emptyMap(),
    val createdAt: Long = System.currentTimeMillis(),
    /** The untouched take, kept when the audio was replaced by Polish so it can be reverted. */
    val sourceFile: String? = null,
    /** Non-destructive clip edits in milliseconds. */
    val trimStartMs: Int = 0,
    val trimEndMs: Int = 0,
    val fadeInMs: Int = 0,
    val fadeOutMs: Int = 0,
    val automationEnabled: Boolean = false,
    val automationStartVolume: Float = 1f,
    val automationEndVolume: Float = 1f,
)

data class SavedSetting(
    val id: String = uid(),
    val trackId: String,
    val trackName: String,
    val savedAt: Long = System.currentTimeMillis(),
    val volume: Float,
    val pan: Float,
    val effects: Map<String, EffectState>,
)

data class Project(
    val id: String = uid(),
    val name: String,
    val updated: Long = System.currentTimeMillis(),
    val tracks: List<Track> = emptyList(),
    val finished: Boolean = false,
    val bpm: Int = 120,
    val musicalKey: String = "C",
    val scale: String = "Major",
    val lyrics: String = "",
    val savedSettings: List<SavedSetting> = emptyList(),
    /** Exported mix inside app storage; lets a finished project play from the library. */
    val mixFile: String? = null,
    val mixFormat: String? = null,
    /** Set when a Pro-only tool/preset has been used; free users may preview, but need Pro to export the mix. */
    val premiumUsed: Boolean = false,
) {
    val lengthSec: Float get() = tracks.maxOfOrNull { (it.durationSec - (it.trimStartMs + it.trimEndMs) / 1000f).coerceAtLeast(0f) + it.offsetMs / 1000f }?.coerceAtLeast(0f) ?: 0f
}

enum class PlanId { Daily, Weekly, Monthly, Yearly }
data class Plan(val id: PlanId, val name: String, val usd: Double, val period: String, val popular: Boolean = false)

val PLANS = listOf(
    Plan(PlanId.Daily, "Daily", 0.5, "24 hours"),
    Plan(PlanId.Weekly, "Weekly", 1.0, "7 days"),
    Plan(PlanId.Monthly, "Monthly", 3.0, "30 days", popular = true),
    Plan(PlanId.Yearly, "Yearly", 34.0, "365 days"),
)

fun uid(): String = UUID.randomUUID().toString()

val KEYS = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
val SCALES = listOf("Major", "Minor", "Harmonic Minor", "Pentatonic Major", "Pentatonic Minor")
