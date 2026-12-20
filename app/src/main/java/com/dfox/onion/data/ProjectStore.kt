package com.dfox.onion.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local-first persistence: one JSON file per project in filesDir/projects.
 * Audio lives next to it in filesDir/audio/<projectId>/ (written by the native engine in milestone 2).
 * Uses org.json so the shell has no extra build dependencies; swap for Room once the schema settles.
 */
class ProjectStore(private val context: Context) {
    private val dir get() = File(context.filesDir, "projects").apply { mkdirs() }
    fun audioDir(projectId: String) = File(context.filesDir, "audio/$projectId").apply { mkdirs() }
    fun exportDir() = File(context.filesDir, "exports").apply { mkdirs() }

    suspend fun loadAll(): List<Project> = withContext(Dispatchers.IO) {
        dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
            runCatching { projectFrom(JSONObject(f.readText())) }.getOrNull()
        }.sortedByDescending { it.updated }
    }

    suspend fun save(p: Project) = withContext(Dispatchers.IO) {
        val tmp = File(dir, "${p.id}.json.tmp")
        tmp.writeText(projectTo(p).toString())
        tmp.renameTo(File(dir, "${p.id}.json"))
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        File(dir, "$id.json").delete()
        File(context.filesDir, "audio/$id").deleteRecursively()
    }

    /**
     * Deletes audio nothing refers to (see [OrphanAudio]). [history] is the project plus its undo/redo snapshots. Files touched within
     * [graceMs] are left alone: a take being written or an import/bake in flight isn't in any project yet. Returns bytes freed.
     */
    suspend fun collectOrphans(projectId: String, history: Collection<Project>, graceMs: Long = 10 * 60_000L): Long = withContext(Dispatchers.IO) {
        val folder = File(context.filesDir, "audio/$projectId")
        val files = folder.listFiles { f -> f.isFile }.orEmpty()
        val now = System.currentTimeMillis()
        val doomed = OrphanAudio.orphans(files.map { it.name }, OrphanAudio.referencedNames(history)).toSet()
        var freed = 0L
        for (f in files) if (f.name in doomed && now - f.lastModified() > graceMs) { val n = f.length(); if (f.delete()) freed += n }
        freed
    }

    // ---- JSON mapping ----
    private fun fxTo(m: Map<String, EffectState>) = JSONObject().also { o ->
        m.forEach { (k, v) -> o.put(k, JSONObject().put("on", v.enabled).put("amt", v.amount).put("preset", v.preset ?: JSONObject.NULL).put("mix", v.mix ?: JSONObject.NULL)) }
    }
    private fun fxFrom(o: JSONObject?): Map<String, EffectState> {
        if (o == null) return emptyMap()
        val out = HashMap<String, EffectState>()
        o.keys().forEach { k ->
            val e = o.getJSONObject(k)
            out[k] = EffectState(e.optBoolean("on"), e.optInt("amt", 50), if (e.isNull("preset")) null else e.optString("preset"), if (e.isNull("mix") || !e.has("mix")) null else e.optInt("mix").coerceIn(0, 100))
        }
        return out
    }
    private fun projectTo(p: Project) = JSONObject().apply {
        put("id", p.id); put("name", p.name); put("updated", p.updated); put("finished", p.finished)
        put("bpm", p.bpm); put("key", p.musicalKey); put("scale", p.scale); put("lyrics", p.lyrics)
        put("mixFile", p.mixFile ?: JSONObject.NULL); put("mixFormat", p.mixFormat ?: JSONObject.NULL); put("premiumUsed", p.premiumUsed)
        p.cropStartMs?.let { put("cropStart", it) }; p.cropEndMs?.let { put("cropEnd", it) }
        put("premiumLegacy", premiumToJson(p.premiumLegacy))
        put("tracks", JSONArray(p.tracks.map { t ->
            JSONObject().put("id", t.id).put("name", t.name).put("kind", t.kind.name).put("color", t.colorIndex)
                .put("dur", t.durationSec.toDouble()).put("file", t.audioFile ?: JSONObject.NULL)
                .put("vol", t.volume.toDouble()).put("pan", t.pan.toDouble()).put("mute", t.muted).put("solo", t.solo)
                .put("offset", t.offsetMs).put("trimStart", t.trimStartMs).put("trimEnd", t.trimEndMs).put("fadeIn", t.fadeInMs).put("fadeOut", t.fadeOutMs).put("autoOn", t.automationEnabled).put("autoStart", t.automationStartVolume.toDouble()).put("autoEnd", t.automationEndVolume.toDouble()).put("premium", premiumToJson(t.premiumUses)).put("fx", fxTo(t.effects)).put("created", t.createdAt).put("src", t.sourceFile ?: JSONObject.NULL).put("lane", t.laneId ?: JSONObject.NULL)
        }))
        put("saved", JSONArray(p.savedSettings.map { s ->
            JSONObject().put("id", s.id).put("trackId", s.trackId).put("trackName", s.trackName).put("at", s.savedAt)
                .put("vol", s.volume.toDouble()).put("pan", s.pan.toDouble()).put("fx", fxTo(s.effects))
        }))
    }
    private fun projectFrom(o: JSONObject): Project {
        val tracks = o.optJSONArray("tracks") ?: JSONArray()
        val saved = o.optJSONArray("saved") ?: JSONArray()
        val trackList = (0 until tracks.length()).map { i ->
            val t = tracks.getJSONObject(i)
            Track(
                id = t.getString("id"), name = t.getString("name"),
                kind = runCatching { TrackKind.valueOf(t.getString("kind")) }.getOrDefault(TrackKind.Vocal),
                colorIndex = t.optInt("color"), durationSec = t.optDouble("dur", 0.0).toFloat(),
                audioFile = t.optString("file").takeIf { !t.isNull("file") && it.isNotEmpty() },
                volume = t.optDouble("vol", 1.0).toFloat(), pan = t.optDouble("pan", 0.0).toFloat(),
                muted = t.optBoolean("mute"), solo = t.optBoolean("solo"), offsetMs = t.optInt("offset"),
                effects = fxFrom(t.optJSONObject("fx")), createdAt = t.optLong("created"), sourceFile = t.optString("src").takeIf { !t.isNull("src") && it.isNotEmpty() },
                trimStartMs = t.optInt("trimStart", 0), trimEndMs = t.optInt("trimEnd", 0), fadeInMs = t.optInt("fadeIn", 0), fadeOutMs = t.optInt("fadeOut", 0), automationEnabled = t.optBoolean("autoOn", false), automationStartVolume = t.optDouble("autoStart", 1.0).toFloat(), automationEndVolume = t.optDouble("autoEnd", 1.0).toFloat(),
                premiumUses = premiumFromJson(t.optJSONArray("premium")),
                laneId = t.optString("lane").takeIf { !t.isNull("lane") && it.isNotEmpty() },
            )
        }
        // Migration: projects saved before the manifest only had the boolean flag. Keep them premium, with one legacy row.
        var legacy = premiumFromJson(o.optJSONArray("premiumLegacy"))
        if (o.optBoolean("premiumUsed", false) && legacy.isEmpty() && trackList.none { it.premiumUses.isNotEmpty() }) legacy = listOf(legacyPremiumUse(o.optLong("updated")))
        return Project(
            id = o.getString("id"), name = o.getString("name"), updated = o.optLong("updated"),
            finished = o.optBoolean("finished"), bpm = o.optInt("bpm", 120), musicalKey = o.optString("key", "C"),
            scale = o.optString("scale", "Major"), lyrics = o.optString("lyrics", ""),
            mixFile = o.optString("mixFile").takeIf { !o.isNull("mixFile") && it.isNotEmpty() },
            mixFormat = o.optString("mixFormat").takeIf { !o.isNull("mixFormat") && it.isNotEmpty() },
            premiumLegacy = legacy,
            cropStartMs = o.optInt("cropStart", -1).takeIf { it >= 0 && o.has("cropStart") },
            cropEndMs = o.optInt("cropEnd", -1).takeIf { it >= 0 && o.has("cropEnd") },
            tracks = trackList,
            savedSettings = (0 until saved.length()).map { i ->
                val s = saved.getJSONObject(i)
                SavedSetting(
                    id = s.getString("id"), trackId = s.getString("trackId"), trackName = s.getString("trackName"),
                    savedAt = s.optLong("at"), volume = s.optDouble("vol", 1.0).toFloat(), pan = s.optDouble("pan", 0.0).toFloat(),
                    effects = fxFrom(s.optJSONObject("fx")),
                )
            },
        ).reconciledPremium()
    }
}
