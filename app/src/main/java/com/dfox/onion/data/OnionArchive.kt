package com.dfox.onion.data

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * .onion project archive, the same layout the web app writes: `project.json` (format "DFoxProject", version 2) plus
 * `audio/track-<i>-clip-<j>.wav`. A web track has one clip. Clips that share a lane (a split) carry a `lane` key and
 * point at the same audio entry; import keeps them in one lane.
 */
/** A restored project and how many of its tracks were left out because the plan does not allow them. */
data class ArchiveImport(val project: Project, val skippedTracks: Int)

object OnionArchive {
    private const val MAX_JSON = 8L * 1024 * 1024
    private const val MAX_AUDIO = 400L * 1024 * 1024
    private val DEFAULT_MIX = mapOf("bass" to 75, "saturation" to 22, "chorus" to 28, "echo" to 12, "reverb" to 14, "stereo" to 45)

    fun export(p: Project, outDir: File): File {
        val safe = p.name.replace(Regex("[^A-Za-z0-9 _.-]"), "_").trim().ifEmpty { "onion-project" }.take(60)
        val out = File(outDir, "$safe.onion")
        val tracks = JSONArray()
        // Each source file is written once. Clips split from the same take (same lane) point at the same audio entry.
        val entries = LinkedHashMap<String, Pair<String, File>>()          // source path -> (entry name, file)
        for ((i, t) in p.tracks.withIndex()) {
            val f = t.audioFile?.let { File(it) }?.takeIf { it.isFile } ?: continue
            val entry = entries.getOrPut(f.absolutePath) { "audio/track-$i-clip-0.wav" to f }.first
            val fx = JSONObject()
            for ((k, e) in t.effects) fx.put(k, JSONObject().put("enabled", e.enabled).put("amount", e.amount).put("mix", e.mix ?: DEFAULT_MIX[k] ?: 100).put("preset", e.preset ?: JSONObject.NULL))
            tracks.put(JSONObject().put("id", t.id).put("name", t.name).put("kind", t.kind.name.lowercase())
                .put("volume", t.volume.toDouble()).put("clipVolume", t.clipVolume.toDouble()).put("pan", t.pan.toDouble()).put("muted", t.muted).put("solo", t.solo)
                .put("offsetMs", t.offsetMs)
                .put("trimStartMs", t.trimStartMs).put("trimEndMs", t.trimEndMs).put("fadeInMs", t.fadeInMs).put("fadeOutMs", t.fadeOutMs)
                .put("automationEnabled", t.automationEnabled).put("automationStartVolume", t.automationStartVolume.toDouble()).put("automationEndVolume", t.automationEndVolume.toDouble())
                .put("premium", premiumToJson(t.premiumUses)).put("effects", fx).put("audio", entry)
                .apply { t.laneId?.let { put("lane", it) } })     // clips with the same lane are one lane on import
        }
        val manifest = JSONObject().put("format", "DFoxProject").put("version", 2).put("name", p.name).put("updated", p.updated)
            .put("musicalKey", p.musicalKey).put("musicalScale", p.scale).put("bpm", p.bpm).put("lyrics", p.lyrics).put("premiumUsed", p.premiumUsed).put("premiumLegacy", premiumToJson(p.premiumLegacy)).put("tracks", tracks)
            .apply { p.cropStartMs?.let { put("cropStartMs", it) }; p.cropEndMs?.let { put("cropEndMs", it) } }
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            z.putNextEntry(ZipEntry("project.json")); z.write(manifest.toString(2).toByteArray()); z.closeEntry()
            for ((name, f) in entries.values) {
                z.putNextEntry(ZipEntry(name))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        return out
    }

    /**
     * Reads an archive into a new project whose audio is written under [audioDir]. Returns null if it isn't a valid archive.
     * Tracks over the plan's limits ([isPro]) are skipped and counted in [ArchiveImport.skippedTracks]. Throws if the archive
     * could not be read or saved; the audio written so far is removed first.
     */
    fun import(ctx: Context, uri: Uri, audioDir: File, projectId: String, isPro: Boolean): ArchiveImport? = try {
        readArchive(ctx, uri, audioDir, projectId, isPro)
    } catch (e: Exception) {
        audioDir.listFiles { f -> f.name.startsWith("import-${projectId.take(8)}-") }.orEmpty().forEach { it.delete() }
        throw e
    }

    /** An audio entry must be one plain file name directly under audio/: no folders, no "..", no control characters. */
    private fun isPlainAudioEntry(name: String): Boolean {
        val leaf = name.removePrefix("audio/")
        return name.startsWith("audio/") && leaf.endsWith(".wav") && leaf.length in 5..120 &&
            !leaf.contains('/') && !leaf.contains('\\') && !leaf.contains("..") && leaf.none { it.isISOControl() }
    }

    private fun readArchive(ctx: Context, uri: Uri, audioDir: File, projectId: String, isPro: Boolean): ArchiveImport? {
        val stream = ctx.contentResolver.openInputStream(uri) ?: return null
        var manifest: JSONObject? = null
        val audio = HashMap<String, File>()
        stream.buffered().use { raw ->
            ZipInputStream(raw).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    val name = e.name
                    if (name == "project.json") {
                        val b = z.readLimited(MAX_JSON) ?: return null
                        manifest = runCatching { JSONObject(String(b)) }.getOrNull() ?: return null
                    } else if (isPlainAudioEntry(name)) {
                        val dest = File(audioDir, "import-${projectId.take(8)}-${name.removePrefix("audio/")}")   // our own file name, never the entry path
                        dest.outputStream().use { o -> if (!z.copyLimited(o, MAX_AUDIO)) { dest.delete(); return null } }
                        audio[name] = dest
                    }
                    z.closeEntry(); e = z.nextEntry
                }
            }
        }
        val m = manifest ?: return null
        if (m.optString("format") != "DFoxProject") return null
        val arr = m.optJSONArray("tracks") ?: return null
        val tracks = ArrayList<Track>()
        var skipped = 0
        val carried = ArrayList<PremiumUse>()
        val laneMap = HashMap<String, String>()                             // lane key in the archive -> new lane key
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            val path = t.optString("audio").ifEmpty { t.optJSONArray("clips")?.optJSONObject(0)?.optString("audio") ?: "" }
            val f = audio[path] ?: continue
            val dur = wavDurationSec(f) ?: continue
            val kind = when (t.optString("kind")) { "beat" -> TrackKind.Beat; "choir" -> TrackKind.Choir; else -> TrackKind.Vocal }
            // The plan's limits: tracks past one beat and one layer (Free), or past 12 layers (Pro), are not imported.
            if (!canAddTrack(tracks, kind, isPro)) { skipped++; continue }
            val fx = HashMap<String, EffectState>()
            t.optJSONObject("effects")?.let { o ->
                for (k in o.keys()) o.optJSONObject(k)?.let { e ->
                    // A mix equal to the web default means "the effect's own default", exactly what the app stores as null; anything else is the user's choice.
                    val mix = if (e.isNull("mix") || !e.has("mix")) null else e.optDouble("mix").toInt().coerceIn(0, 100).takeIf { m -> m != (DEFAULT_MIX[k] ?: 100) }
                    fx[k] = EffectState(e.optBoolean("enabled"), e.optDouble("amount", 50.0).toInt().coerceIn(0, 100), e.optString("preset").takeIf { s -> s.isNotEmpty() && !e.isNull("preset") }, mix)
                }
            }
            // Clip edits: same limits the editor applies (cropClip), so a hand-edited or web archive can't produce an impossible clip.
            val maxMs = (dur * 1000f).toInt().coerceAtLeast(0)
            val trimStart = t.optInt("trimStartMs", 0).coerceIn(0, maxMs)
            val trimEnd = t.optInt("trimEndMs", 0).coerceIn(0, (maxMs - trimStart - 10).coerceAtLeast(0))
            val avail = (maxMs - trimStart - trimEnd).coerceAtLeast(0)
            val fadeIn = t.optInt("fadeInMs", 0).coerceIn(0, minOf(2000, avail))
            val fadeOut = t.optInt("fadeOutMs", 0).coerceIn(0, minOf(2000, (avail - fadeIn).coerceAtLeast(0)))
            // Lanes keep their grouping. The archive's lane key is remapped so it can't clash with ids in this app.
            val lane = t.optString("lane").takeIf { it.isNotEmpty() }?.let { old -> laneMap.getOrPut(old) { uid() } }
            tracks += Track(
                id = uid(), name = t.optString("name", "Track ${i + 1}").take(128), laneId = lane,
                kind = kind,
                colorIndex = tracks.size % 6, durationSec = dur, audioFile = f.absolutePath,
                volume = t.optDouble("volume", 1.0).toFloat().let { VolumeScale.clamp(it) }, clipVolume = t.optDouble("clipVolume", 1.0).toFloat().let { VolumeScale.clamp(it) }, pan = t.optDouble("pan", 0.0).toFloat().coerceIn(-1f, 1f),
                muted = t.optBoolean("muted"), solo = t.optBoolean("solo"), offsetMs = t.optInt("offsetMs").coerceIn(-2000, 600_000), effects = fx,
                trimStartMs = trimStart, trimEndMs = trimEnd, fadeInMs = fadeIn, fadeOutMs = fadeOut,
                automationEnabled = t.optBoolean("automationEnabled", false),
                automationStartVolume = t.optDouble("automationStartVolume", 1.0).toFloat().let { VolumeScale.clamp(it) },
                automationEndVolume = t.optDouble("automationEndVolume", 1.0).toFloat().let { VolumeScale.clamp(it) },
                // Chain uses stay with the track. Render uses are baked into the archived audio and the untouched take is not archived, so they move to the project level.
                premiumUses = premiumFromJson(t.optJSONArray("premium")).filter { it.kind == PremiumKind.Chain },
            )
            carried += premiumFromJson(t.optJSONArray("premium")).filter { it.kind != PremiumKind.Chain }
        }
        // Audio that no imported track uses (skipped tracks, or entries nothing referenced) is not kept.
        val used = tracks.mapNotNullTo(HashSet()) { it.audioFile }
        audio.values.forEach { if (it.absolutePath !in used) it.delete() }
        if (tracks.isEmpty()) return null
        // Project-level rows: explicit ones, render uses from tracks, and a legacy row for web/older archives that only carry the flag.
        var legacy = (premiumFromJson(m.optJSONArray("premiumLegacy")) + carried.map { it.copy(id = "imported:${it.id}", kind = PremiumKind.Legacy) }).distinctBy { it.id }
        if (m.optBoolean("premiumUsed", false) && legacy.isEmpty() && tracks.none { it.premiumUses.isNotEmpty() }) legacy = listOf(legacyPremiumUse())
        return ArchiveImport(Project(
            id = projectId, name = m.optString("name", "Imported project").take(128).ifEmpty { "Imported project" }, tracks = tracks,
            bpm = m.optInt("bpm", 120).coerceIn(40, 240), musicalKey = m.optString("musicalKey", "C"), scale = m.optString("musicalScale", "Major"), lyrics = m.optString("lyrics", ""), premiumLegacy = legacy,
            cropStartMs = m.optInt("cropStartMs", -1).takeIf { it >= 0 && m.has("cropStartMs") },
            cropEndMs = m.optInt("cropEndMs", -1).takeIf { it >= 0 && m.has("cropEndMs") },
        ).reconciledPremium(), skipped)
    }

    /** Length of a PCM/float WAV from its header (works for files with a header left unfinalised). */
    fun wavDurationSec(f: File): Float? = runCatching {
        RandomAccessFile(f, "r").use { raf ->
            val len = raf.length()
            val head = ByteArray(12); raf.readFully(head)
            if (String(head, 0, 4) != "RIFF" || String(head, 8, 4) != "WAVE") return null
            var ch = 0; var rate = 0; var bits = 0
            while (raf.filePointer + 8 <= len) {
                val h = ByteArray(8); raf.readFully(h)
                val id = String(h, 0, 4); val sz = ByteBuffer.wrap(h, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                if (id == "fmt ") {
                    val b = ByteArray(minOf(sz, 64L).toInt()); raf.readFully(b)
                    val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                    ch = bb.getShort(2).toInt(); rate = bb.getInt(4); bits = bb.getShort(14).toInt()
                    raf.seek(raf.filePointer + (sz - b.size) + (sz and 1))
                } else if (id == "data") {
                    val bytes = if (sz == 0L || sz > len - raf.filePointer) len - raf.filePointer else sz
                    if (ch <= 0 || rate <= 0 || bits <= 0) return null
                    return (bytes / (ch * (bits / 8)).toDouble() / rate).toFloat()
                } else raf.seek(raf.filePointer + sz + (sz and 1))
            }
            null
        }
    }.getOrNull()

    private fun ZipInputStream.readLimited(max: Long): ByteArray? {
        val o = java.io.ByteArrayOutputStream(); return if (copyLimited(o, max)) o.toByteArray() else null
    }
    private fun ZipInputStream.copyLimited(o: java.io.OutputStream, max: Long): Boolean {
        val buf = ByteArray(64 * 1024); var total = 0L
        while (true) { val n = read(buf); if (n < 0) return true; total += n; if (total > max) return false; o.write(buf, 0, n) }
    }
}
