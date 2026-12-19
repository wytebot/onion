package com.dfox.onion.export

import android.content.Context
import com.dfox.onion.account.AuthRepo
import com.dfox.onion.account.BillingApi
import com.dfox.onion.audio.AacEncoder
import com.dfox.onion.audio.AudioHost
import com.dfox.onion.audio.Mp3Encoder
import com.dfox.onion.audio.OfflineRenderer
import com.dfox.onion.data.Project
import com.dfox.onion.data.ProjectStore
import com.dfox.onion.data.audibleStemTracks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Renders one export job from the project saved on disk. Runs in ExportService, so it must not depend on any
 * Activity or ViewModel. Returns the job in state Ready (with [ExportJob.file]) or Failed (with a message).
 *
 * The render uses its own offline context, so it never touches the live Studio engine: playback and recording
 * continue while an export runs, and the open project is not replaced.
 */
object ExportRunner {
    suspend fun run(ctx: Context, job: ExportJob): ExportJob {
        fun failed(msg: String) = job.copy(state = JobState.Failed, message = msg)

        val store = ProjectStore(ctx)
        val p = store.loadAll().firstOrNull { it.id == job.projectId }
            ?: return failed("This project is no longer on the device.")

        // Re-check Pro now: the entitlement may have lapsed while the job waited in the queue.
        if (p.premiumUsed) {
            val verified = BillingApi(AuthRepo(ctx)).status()
                ?: return failed("Connect to the internet to verify Onion Pro, then tap Retry.")
            if (!verified.active || verified.expiresAt <= verified.serverTime) {
                return failed("This project uses Pro tools. Activate Pro, then tap Retry.")
            }
        }

        val audible = if (job.stems) audibleStemTracks(p.tracks) else p.tracks.filter { it.audioFile != null }
        if (audible.isEmpty()) return failed("Nothing audible to export.")

        val dir = store.exportDir()
        val base = "${p.name.replace(Regex("[^A-Za-z0-9 _.-]"), "_").trim().ifEmpty { "onion-mix" }.take(60)}-${job.id.take(6)}"

        // Shared with preview renders so heavy CPU work runs one at a time. Playback and recording are not held here.
        val rate = AudioHost.offlineRate()
        return AudioHost.renderLock.withLock {
            val out = if (job.stems) renderStems(p, rate, job.format, base, dir) else renderMix(p, rate, job.format, base, dir)
            if (out == null) failed("Export failed. Check there is free storage, then tap Retry.")
            else job.copy(state = JobState.Ready, file = out.absolutePath, message = null)
        }
    }

    private suspend fun renderMix(p: Project, rate: Int, ext: String, base: String, dir: File): File? {
        val wav = File(dir, if (ext == "wav") "$base.wav" else "$base.render.wav")
        if (OfflineRenderer.renderMix(p, rate, wav) == null) { wav.delete(); return null }
        if (ext == "wav") return wav
        val out = File(dir, "$base.$ext")
        val ok = encodeTo(wav, ext, out)
        wav.delete()
        return if (ok) out else null
    }

    /** One file per audible track in [ext], zipped as "<base>-stems.zip". Partial output is removed on failure. */
    private suspend fun renderStems(p: Project, rate: Int, ext: String, base: String, dir: File): File? {
        val stemDir = File(dir, "$base-stems").apply { deleteRecursively(); mkdirs() }
        try {
            val files = mutableListOf<File>()
            for ((i, t) in audibleStemTracks(p.tracks).withIndex()) {
                val label = t.name.replace(Regex("[^A-Za-z0-9 _.-]"), "_").trim().ifEmpty { "track" }.take(40)
                val stemBase = "%02d-%s".format(i + 1, label)
                val wav = File(stemDir, "$stemBase.wav")
                if (OfflineRenderer.renderStem(p, rate, t.id, wav) == null) { wav.delete(); return null }
                if (ext == "wav") { files += wav; continue }
                val out = File(stemDir, "$stemBase.$ext")
                val ok = encodeTo(wav, ext, out)
                wav.delete()
                if (!ok) return null
                files += out
            }
            val zip = File(dir, "$base-stems.zip")
            val zipped = withContext(Dispatchers.IO) {
                runCatching {
                    ZipOutputStream(zip.outputStream().buffered()).use { z ->
                        for (f in files) { z.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
                    }
                }.isSuccess
            }
            if (!zipped) { zip.delete(); return null }
            return zip
        } finally {
            stemDir.deleteRecursively()
        }
    }

    private suspend fun encodeTo(wav: File, ext: String, out: File): Boolean = withContext(Dispatchers.Default) {
        if (ext == "mp3") Mp3Encoder.wavToMp3(wav, out, 192) else AacEncoder.wavToM4a(wav, out)
    }
}
