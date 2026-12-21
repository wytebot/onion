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
    /** Pro features this track currently depends on; see PremiumManifest.kt. Copied with the track on duplicate/split. */
    val premiumUses: List<PremiumUse> = emptyList(),
    /**
     * Clips that sit in the same lane share this id (a split puts both halves in one lane). Null = the clip has its own lane.
     * Lane-level settings (volume, pan, mute, solo, effects, automation) are kept equal across the lane's clips.
     */
    val laneId: String? = null,
    /** How the audio was rendered (voice stage and Auto tools); null for a take nothing was applied to. See [TrackRender]. */
    val render: TrackRender? = null,
    /** Strength of Auto Fade when it set this clip's fades (it only counts while the fades still match). */
    val autoFadeStrength: Int? = null,
    /**
     * This clip's own volume, a plain linear gain like [volume] (1.0 = 0 dB). Unlike [volume] it is NOT shared across the lane:
     * the engine plays layer fader times clip volume, so one clip can be raised or lowered alone.
     */
    val clipVolume: Float = 1f,
)

/** The lane a clip belongs to. A clip without a [Track.laneId] is its own lane. */
val Track.lane: String get() = laneId ?: id

/** The gain the audio engine and the export use for this clip: the layer fader times the clip's own volume. */
val Track.effectiveVolume: Float get() = VolumeScale.effective(volume, clipVolume)

/**
 * The effects the audio engine, the offline render and the preview cache actually use. A beat never has effects: whatever is
 * stored on a beat (an old project, a paste) is ignored here, so it sounds the same as a beat with none.
 */
val Track.audibleEffects: Map<String, EffectState> get() = if (RAW_VOCALS || kind == TrackKind.Beat) emptyMap() else effects

/** Set true to make vocals play, monitor and export exactly as captured. Saved settings are kept either way. */
const val RAW_VOCALS = false

/** The file to play or export. In raw mode a processed vocal falls back to its untouched take, if that still exists. */
val Track.playbackFile: String? get() =
    if (RAW_VOCALS && kind != TrackKind.Beat) sourceFile?.takeIf { java.io.File(it).isFile } ?: audioFile else audioFile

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
    /** Project-level Pro rows with no track to attach to (legacy flag, web import). Track-level uses live on [Track.premiumUses]. */
    val premiumLegacy: List<PremiumUse> = emptyList(),
    /**
     * Project crop on the timeline, applied to every track at export. Null start = from the start of the content,
     * null end = to the end of the content. The cropped audio stays in the project and can be dragged back.
     */
    val cropStartMs: Int? = null,
    val cropEndMs: Int? = null,
) {
    /** Free users may preview, but need server-verified Pro to export when this is true. Derived from the manifest. */
    val premiumUsed: Boolean get() = premiumLegacy.isNotEmpty() || tracks.any { it.premiumUses.isNotEmpty() }
    val lengthSec: Float get() = tracks.maxOfOrNull { (it.durationSec - (it.trimStartMs + it.trimEndMs) / 1000f).coerceAtLeast(0f) + it.offsetMs / 1000f }?.coerceAtLeast(0f) ?: 0f
}

/**
 * Tracks that get their own stem: the ones the mix actually plays. If any track is soloed, only soloed tracks play;
 * otherwise every unmuted track plays. Tracks with no audio are skipped.
 */
fun audibleStemTracks(tracks: List<Track>): List<Track> {
    val anySolo = tracks.any { it.solo }
    return tracks.filter { it.audioFile != null && (if (anySolo) it.solo else !it.muted) }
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
