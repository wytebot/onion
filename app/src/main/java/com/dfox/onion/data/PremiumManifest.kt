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
fun Track.reconciledPremium(): Track {
    if (premiumUses.isEmpty()) return this
    val kept = premiumUses.filter { u ->
        when (u.kind) {
            PremiumKind.Render -> sourceFile != null && audioFile != null
            PremiumKind.Chain -> PHONE_PRO_CARDS.firstOrNull { "card:${premiumSlug(it.name)}" == u.id }?.let { chainStillActive(this, it) } ?: true
            PremiumKind.Legacy -> true
        }
    }
    return if (kept.size == premiumUses.size) this else copy(premiumUses = kept)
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
