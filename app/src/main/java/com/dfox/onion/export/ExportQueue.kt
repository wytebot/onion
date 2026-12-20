package com.dfox.onion.export

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class JobState { Queued, Rendering, Ready, Failed }

/** One export request. [file] is set when Ready; [applied] means a mix result has been written back to its project. */
data class ExportJob(
    val id: String,
    val projectId: String,
    val projectName: String,
    val format: String,
    val stems: Boolean,
    val state: JobState,
    val attempts: Int = 0,
    val file: String? = null,
    val message: String? = null,
    val applied: Boolean = false,
    val createdAt: Long,
    /** Save into shared storage (Music or Downloads) as soon as the render finishes, even if the app was closed meanwhile. */
    val publish: Boolean = false,
    /** content:// URI of the published copy, once it exists. */
    val savedUri: String? = null,
) {
    val active: Boolean get() = state == JobState.Queued || state == JobState.Rendering
}

/** Pure queue rules, kept free of Android APIs so they can be unit-tested on the JVM. */
object ExportQueueLogic {
    /** A job that was still rendering when the process died is retried this many times in total, then marked failed. */
    const val MAX_ATTEMPTS = 2

    fun recoverAfterRestart(jobs: List<ExportJob>): List<ExportJob> = jobs.map { j ->
        when {
            j.state != JobState.Rendering -> j
            j.attempts >= MAX_ATTEMPTS -> j.copy(state = JobState.Failed, message = "Export stopped twice. Tap Retry to try again.")
            else -> j.copy(state = JobState.Queued)
        }
    }

    fun nextQueued(jobs: List<ExportJob>): ExportJob? = jobs.filter { it.state == JobState.Queued }.minByOrNull { it.createdAt }

    /** Finished mix exports whose file hasn't been written back to the project yet. Stems don't change the project. */
    fun pendingApply(jobs: List<ExportJob>): List<ExportJob> = jobs.filter { it.state == JobState.Ready && !it.stems && !it.applied }

    /** Removes a job only while it is still queued. A job that has started rendering can't be cancelled. */
    fun cancelQueued(jobs: List<ExportJob>, id: String): List<ExportJob> = jobs.filterNot { it.id == id && it.state == JobState.Queued }

    /** Removes a finished job's record (its file is cleaned up separately). Active jobs are never removed. */
    fun removeFinished(jobs: List<ExportJob>, id: String): List<ExportJob> = jobs.filterNot { it.id == id && !it.active }

    /** Keeps every active job and the newest [keepFinished] finished ones, in their original order. */
    fun trim(jobs: List<ExportJob>, keepFinished: Int = 20): List<ExportJob> {
        val keep = jobs.filter { !it.active }.sortedByDescending { it.createdAt }.take(keepFinished).toSet()
        return jobs.filter { it.active || it in keep }
    }
}

fun ExportJob.statusLine(): String = when (state) {
    JobState.Queued -> "Export queued. It runs in the background."
    JobState.Rendering -> "Exporting in the background…"
    JobState.Ready -> if (savedUri != null) "Saved to ${PublishNames.placeLabel(stems)} (${if (stems) "stems zip" else format.uppercase()})"
        else if (publish) "Export ready, but it couldn't be saved to ${PublishNames.placeLabel(stems)}. Share it instead."
        else "Last export ready (${if (stems) "stems zip" else format.uppercase()})"
    JobState.Failed -> message ?: "Export failed"
}

/**
 * In-process owner of the export queue. Writes queue.json on every change, so jobs survive the app being closed.
 * Call [init] once at startup; it recovers jobs that were rendering when the process last died.
 */
object ExportHub {
    private val lock = Any()
    private var file: File? = null
    private var draining = false
    private val _jobs = MutableStateFlow<List<ExportJob>>(emptyList())
    val jobs: StateFlow<List<ExportJob>> = _jobs

    fun init(ctx: Context) {
        synchronized(lock) {
            if (file != null) return
            val f = File(ctx.filesDir, "exports/queue.json").also { it.parentFile?.mkdirs() }
            file = f
            _jobs.value = ExportQueueLogic.recoverAfterRestart(readFile(f))
            writeFile(_jobs.value)
        }
    }

    fun add(job: ExportJob) = mutate { it + job }

    fun update(id: String, change: (ExportJob) -> ExportJob) = mutate { list -> list.map { if (it.id == id) change(it) else it } }

    fun markApplied(id: String) = update(id) { it.copy(applied = true) }

    /** Takes the next queued job and marks it rendering (with one more attempt). Null when nothing is queued. */
    fun claimNext(): ExportJob? {
        synchronized(lock) {
            val next = ExportQueueLogic.nextQueued(_jobs.value) ?: return null
            val claimed = next.copy(state = JobState.Rendering, attempts = next.attempts + 1, message = null)
            _jobs.value = _jobs.value.map { if (it.id == next.id) claimed else it }
            writeFile(_jobs.value)
            return claimed
        }
    }

    /** Called by the worker when claimNext found nothing. True means the worker may stop (nothing arrived meanwhile). */
    /** The system stopped the service (its time limit): release the drain lock and queue again the job that was rendering. */
    fun pauseDrain() = synchronized(lock) {
        draining = false
        mutate { list -> list.map { if (it.state == JobState.Rendering) it.copy(state = JobState.Queued, message = null) else it } }
    }

    fun finishDrain(): Boolean = synchronized(lock) {
        if (ExportQueueLogic.nextQueued(_jobs.value) != null) false else { draining = false; true }
    }

    /** True if the caller should start the drain loop; false if a worker is already running. */
    fun tryStartDrain(): Boolean = synchronized(lock) { if (draining) false else { draining = true; true } }

    fun hasQueued(): Boolean = ExportQueueLogic.nextQueued(_jobs.value) != null

    fun cancelQueued(id: String) = mutate { ExportQueueLogic.cancelQueued(it, id) }

    fun removeFinished(id: String) = mutate { ExportQueueLogic.removeFinished(it, id) }

    private fun mutate(change: (List<ExportJob>) -> List<ExportJob>) = synchronized(lock) {
        val next = ExportQueueLogic.trim(change(_jobs.value))
        _jobs.value = next
        writeFile(next)
    }

    private fun writeFile(list: List<ExportJob>) {
        val f = file ?: return
        val arr = JSONArray()
        for (j in list) arr.put(JSONObject().apply {
            put("id", j.id); put("projectId", j.projectId); put("projectName", j.projectName)
            put("format", j.format); put("stems", j.stems); put("state", j.state.name)
            put("attempts", j.attempts); put("applied", j.applied); put("createdAt", j.createdAt); put("publish", j.publish)
            j.file?.let { put("file", it) }; j.message?.let { put("message", it) }; j.savedUri?.let { put("savedUri", it) }
        })
        val tmp = File(f.parentFile, "${f.name}.tmp")
        runCatching { tmp.writeText(arr.toString()); if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) } }
    }

    private fun readFile(f: File): List<ExportJob> {
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ExportJob(
                    id = o.getString("id"), projectId = o.getString("projectId"), projectName = o.getString("projectName"),
                    format = o.getString("format"), stems = o.getBoolean("stems"), state = JobState.valueOf(o.getString("state")),
                    attempts = o.optInt("attempts"), applied = o.optBoolean("applied"), createdAt = o.getLong("createdAt"),
                    file = o.optString("file").takeIf { it.isNotEmpty() }, message = o.optString("message").takeIf { it.isNotEmpty() },
                    publish = o.optBoolean("publish"), savedUri = o.optString("savedUri").takeIf { it.isNotEmpty() },
                )
            }
        } catch (e: Exception) {
            // Keep the unreadable file for inspection rather than silently discarding the queue.
            f.renameTo(File(f.parentFile, "queue.corrupt.json"))
            emptyList()
        }
    }
}
