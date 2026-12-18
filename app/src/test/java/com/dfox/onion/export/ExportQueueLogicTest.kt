package com.dfox.onion.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportQueueLogicTest {
    private fun job(
        id: String, state: JobState, created: Long = 0L, attempts: Int = 0, stems: Boolean = false, applied: Boolean = false,
    ) = ExportJob(id = id, projectId = "p", projectName = "Song", format = "wav", stems = stems, state = state,
        attempts = attempts, createdAt = created, applied = applied, file = if (state == JobState.Ready) "/x/$id.wav" else null)

    @Test fun rendering_job_is_requeued_after_a_restart() {
        val r = ExportQueueLogic.recoverAfterRestart(listOf(job("a", JobState.Rendering, attempts = 1)))
        assertEquals(JobState.Queued, r[0].state)
    }

    @Test fun rendering_job_that_already_failed_twice_is_not_retried_forever() {
        val r = ExportQueueLogic.recoverAfterRestart(listOf(job("a", JobState.Rendering, attempts = ExportQueueLogic.MAX_ATTEMPTS)))
        assertEquals(JobState.Failed, r[0].state)
        assertTrue(r[0].message!!.contains("Retry"))
    }

    @Test fun finished_jobs_are_left_alone_on_restart() {
        val ready = job("a", JobState.Ready)
        assertEquals(ready, ExportQueueLogic.recoverAfterRestart(listOf(ready))[0])
    }

    @Test fun next_job_is_the_oldest_queued_one() {
        val next = ExportQueueLogic.nextQueued(listOf(job("new", JobState.Queued, 20), job("old", JobState.Queued, 10), job("busy", JobState.Rendering, 1)))
        assertEquals("old", next?.id)
    }

    @Test fun no_queued_job_gives_null() {
        assertNull(ExportQueueLogic.nextQueued(listOf(job("a", JobState.Ready))))
    }

    @Test fun only_finished_mix_exports_are_written_back_to_projects() {
        val pending = ExportQueueLogic.pendingApply(listOf(
            job("mix", JobState.Ready),
            job("stems", JobState.Ready, stems = true),
            job("done", JobState.Ready, applied = true),
            job("running", JobState.Rendering),
        ))
        assertEquals(listOf("mix"), pending.map { it.id })
    }

    @Test fun trim_keeps_active_jobs_and_the_newest_finished_ones() {
        val jobs = listOf(job("q", JobState.Queued, 0)) + (1..5).map { job("f$it", JobState.Ready, it.toLong()) }
        val kept = ExportQueueLogic.trim(jobs, keepFinished = 2).map { it.id }
        assertEquals(listOf("q", "f4", "f5"), kept)
    }

    @Test fun status_line_names_the_failure() {
        assertEquals("boom", job("a", JobState.Failed).copy(message = "boom").statusLine())
    }

    @Test fun cancel_removes_only_queued_jobs() {
        val jobs = listOf(job("q", JobState.Queued), job("r", JobState.Rendering))
        assertEquals(listOf("r"), ExportQueueLogic.cancelQueued(jobs, "q").map { it.id })
        assertEquals(listOf("q", "r"), ExportQueueLogic.cancelQueued(jobs, "r").map { it.id })
    }

    @Test fun remove_only_finished_jobs() {
        val jobs = listOf(job("q", JobState.Queued), job("f", JobState.Failed), job("r", JobState.Rendering))
        assertEquals(listOf("q", "r"), ExportQueueLogic.removeFinished(jobs, "f").map { it.id })
        assertEquals(listOf("q", "f", "r"), ExportQueueLogic.removeFinished(jobs, "q").map { it.id })
    }
}
