package com.dfox.onion.data

import kotlin.math.roundToInt

/**
 * The automatic one-tap tools. They live in the FX page's "Auto tools" category (one strength card each) and,
 * once applied, show in the studio dock like any other effect, with the same strength card in a sheet.
 *
 * [renders] tools bake a new take (slow, applied on demand); Auto Fade is a live clip edit.
 */
data class AutoTool(
    val key: String, val name: String, val blurb: String, val pro: Boolean,
    /** Strength the card starts at; for the render tools it matches what the old one-tap button used. */
    val defaultStrength: Int, val renders: Boolean = true,
)

val AUTO_TOOLS: List<AutoTool> = listOf(
    AutoTool("autoClean", "Auto Clean", "Loud, bassy, punchy, steady and auto tuned in one pass. Higher is heavier.", true, 100),
    AutoTool("denoise", "Denoise Voice", "Removes hiss and room noise. Higher removes more, but can thin the voice.", true, 25),
    AutoTool("autoKey", "Auto Key Corrector", "Pulls every note to the project's key and scale. Always corrects fully. Higher is a faster snap.", true, 100),
    AutoTool("phoneMic", "Phone Mic Fix", "Cuts rumble and boxiness and brings back air from a phone mic.", true, 80),
    AutoTool("repair", "Repair Take", "De-clips, then tames plosives and breaths.", true, 75),
    AutoTool("autoLevel", "Auto Level", "Steadies the loudness and peaks of the take.", false, 85),
    AutoTool("autoFade", "Auto Fade", "A soft fade in and out on the clip. Higher is longer.", false, 50, renders = false),
)

fun autoTool(key: String): AutoTool? = AUTO_TOOLS.firstOrNull { it.key == key }

/** Premium-manifest ids of the Pro render tools, so a re-render or a removal can reset exactly these. */
val AUTO_PREMIUM_IDS: Set<String> = AUTO_TOOLS.filter { it.pro }.map { "render:${premiumSlug(it.name)}" }.toSet()

data class AutoStep(val key: String, val strength: Int)

/**
 * What a track's audio was rendered from, saved with the track. One pipeline: [base] (the take before any of this) goes through the voice
 * stage (pitch shift, then Auto Tune) and then the [steps] (the Auto tools, in the order they were applied) to give [last].
 * Changing any one of them re-renders from [base], so nothing stacks on a previous render, and a Tune or Polish never loses the Auto tools.
 * Only trusted while the track still plays [last] (see [validRender]).
 */
data class TrackRender(
    val base: String,
    val last: String,
    val tune: Int = 0,
    val shift: Int = 0,
    val tuneLabel: String? = null,
    val shiftLabel: String? = null,
    val steps: List<AutoStep> = emptyList(),
)

/** The pipeline that still describes this track's audio, or null (the audio was replaced by something else since). */
fun Track.validRender(): TrackRender? = render?.takeIf { it.last == audioFile }

/** Auto Fade lengths in ms for a strength 0..100: 50% gives the old 180 ms in and 260 ms out, never more than a quarter of the clip each. */
fun autoFadeMs(t: Track, strength: Int): Pair<Int, Int> {
    val total = (t.durationSec * 1000).roundToInt().coerceAtLeast(0)
    val start = t.trimStartMs.coerceIn(0, total)
    val end = t.trimEndMs.coerceIn(0, (total - start).coerceAtLeast(0))
    val quarter = ((total - start - end) / 4).coerceAtLeast(0)
    val s = strength.coerceIn(0, 100)
    return minOf(quarter, 360 * s / 100) to minOf(quarter, 520 * s / 100)
}

/** The strength an auto tool is applied at on this track right now, or null when it is not applied (or the track's audio or fades changed since). */
fun autoStrengthOf(t: Track, key: String): Int? {
    if (key == "autoFade") {
        val s = t.autoFadeStrength ?: return null
        return s.takeIf { autoFadeMs(t, s) == (t.fadeInMs to t.fadeOutMs) && (t.fadeInMs > 0 || t.fadeOutMs > 0) }
    }
    return t.validRender()?.steps?.firstOrNull { it.key == key }?.strength
}
