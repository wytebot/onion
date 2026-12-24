package com.dfox.onion.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Premium usage manifest.
 *
 * Replaces the old project-wide `premiumUsed` boolean. Each Pro feature a track actually depends on is recorded on
 * that track ([Track.premiumUses]), so the record travels with duplicated/split tracks and is dropped again when the
 * dependency goes away (take reverted, effect chain changed, track removed). A project is "premium" exactly when its
 * manifest is non-empty; nothing here grants Pro, the server-verified entitlement still decides whether export runs.
 */
enum class PremiumKind {
    /** Baked into the track's audio file (Auto Clean, Denoise, tuning). Valid while the untouched take is kept as [Track.sourceFile]. */
    Render,
    /** A Pro sound card applied to the track's live effect chain. Valid while the chain still matches the card. */
    Chain,
    /** A Pro effect in the standard effect rack. */
    Effect,
    /** A project that carried the old `premiumUsed` flag (or a web import) with no per-feature detail. Kept until the project is rebuilt. */
    Legacy,
}

data class PremiumUse(
    val id: String,
    val label: String,
    val kind: PremiumKind,
    val firstUsedAt: Long,
    val lastUsedAt: Long = firstUsedAt,
    val count: Int = 1,
)

/** One manifest row: a use plus the track it belongs to (null for project-level legacy rows). */
data class PremiumManifestEntry(val trackId: String?, val trackName: String?, val use: PremiumUse)

const val LEGACY_PREMIUM_ID = "legacy:premium-flag"

fun legacyPremiumUse(now: Long = System.currentTimeMillis()) =
    PremiumUse(LEGACY_PREMIUM_ID, "Pro tools (earlier version)", PremiumKind.Legacy, now)

fun premiumSlug(label: String) = label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

/** Records one use of a Pro feature; repeated use of the same feature bumps the count instead of adding a row. */
fun List<PremiumUse>.recorded(id: String, label: String, kind: PremiumKind, now: Long = System.currentTimeMillis()): List<PremiumUse> {
    val existing = firstOrNull { it.id == id }
    return if (existing == null) this + PremiumUse(id, label, kind, now)
    else map { if (it.id == id) it.copy(lastUsedAt = now, count = it.count + 1) else it }
}

fun Track.withPremium(id: String, label: String, kind: PremiumKind, now: Long = System.currentTimeMillis()) =
    copy(premiumUses = premiumUses.recorded(id, label, kind, now))

/** True while the effect chain and pan still reflect the card, i.e. the sound still depends on that Pro card. */
fun chainStillActive(t: Track, card: PhoneProCard): Boolean {
    if (card.levels.isEmpty() && card.pan == null) return false
    val fxOk = card.levels.keys.all { k ->
        val e = t.effects[k]
        e != null && e.enabled && (card.presets[k] == null || e.preset == card.presets[k])
    }
    val panOk = card.pan?.let { t.pan == it } ?: true
    return fxOk && panOk
}

/** Drops uses whose dependency no longer exists on this track. Legacy rows are never dropped here. */
fun effectStillActive(t: Track, key: String): Boolean = EFFECTS.firstOrNull { it.key == key && isProUse(t, it) }?.let { t.effects[key]?.enabled == true } ?: false

/** Pro rack effects, plus the pitch effect when it was set by a Pro chip. */
private fun isProUse(t: Track, d: FxDef): Boolean = d.pro || (d.key == "pitch" && t.effects["pitch"]?.preset?.endsWith("(Pro)") == true)

/** Also adds a row for every Pro rack effect that is on but not recorded (new takes, pasted clips, saved settings, imports). */
fun Track.reconciledPremium(): Track {
    val missing = EFFECTS.filter { d -> isProUse(this, d) && effects[d.key]?.enabled == true && premiumUses.none { it.id == "effect:${d.key}" } }
    if (premiumUses.isEmpty() && missing.isEmpty()) return this
    val kept = premiumUses.filter { u ->
        when (u.kind) {
            PremiumKind.Render -> sourceFile != null && audioFile != null
            PremiumKind.Chain -> PHONE_PRO_CARDS.firstOrNull { "card:${premiumSlug(it.name)}" == u.id }?.let { chainStillActive(this, it) } ?: true
            PremiumKind.Effect -> EFFECTS.firstOrNull { "effect:${it.key}" == u.id && isProUse(this, it) }?.let { effectStillActive(this, it.key) } ?: false
            PremiumKind.Legacy -> true
        }
    }
    if (missing.isEmpty()) return if (kept.size == premiumUses.size) this else copy(premiumUses = kept)
    val now = System.currentTimeMillis()
    return copy(premiumUses = kept + missing.map { PremiumUse("effect:${it.key}", it.name, PremiumKind.Effect, now) })
}

/** Rows that describe the live lane settings, which a clip joining the lane also takes on. */
fun List<PremiumUse>.laneRows() = filter { it.kind == PremiumKind.Chain || it.kind == PremiumKind.Effect }

/** Rows for Pro work that is now part of the audio itself (merged clips), so it can't be dropped as "no longer used". */
fun List<PremiumUse>.baked() = map {
    if (it.kind == PremiumKind.Legacy) it else it.copy(id = "baked:${it.id}", kind = PremiumKind.Legacy)
}

fun Project.reconciledPremium(): Project {
    val t = tracks.map { it.reconciledPremium() }
    return if (t.indices.all { t[it] === tracks[it] }) this else copy(tracks = t)
}

val Project.premiumManifest: List<PremiumManifestEntry>
    get() = premiumLegacy.map { PremiumManifestEntry(null, null, it) } +
        tracks.flatMap { t -> t.premiumUses.map { PremiumManifestEntry(t.id, t.name, it) } }

/** Distinct feature labels, in first-use order, for UI and messages. */
val Project.premiumFeatureLabels: List<String>
    get() = premiumManifest.sortedBy { it.use.firstUsedAt }.map { it.use.label }.distinct()

// ---- JSON (shared by ProjectStore and OnionArchive) ----
fun premiumToJson(l: List<PremiumUse>): JSONArray = JSONArray(l.map { u ->
    JSONObject().put("id", u.id).put("label", u.label).put("kind", u.kind.name).put("first", u.firstUsedAt).put("last", u.lastUsedAt).put("count", u.count)
})
fun premiumFromJson(a: JSONArray?): List<PremiumUse> {
    if (a == null) return emptyList()
    return (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val first = o.optLong("first", 0L)
        PremiumUse(id, o.optString("label", id).take(80), runCatching { PremiumKind.valueOf(o.getString("kind")) }.getOrDefault(PremiumKind.Legacy), first, o.optLong("last", first), o.optInt("count", 1).coerceAtLeast(1))
    }.distinctBy { it.id }
}
