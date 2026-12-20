package com.dfox.onion.export

import org.junit.Assert.assertEquals
import org.junit.Test

class ExportCleanupTest {
    private val now = 10_000_000_000L
    private val old = now - ExportCleanup.MIN_AGE_MS - 1
    private val young = now - 1_000

    @Test fun removes_old_unreferenced_audio_exports() {
        val files = listOf("/e/mix.wav" to old, "/e/stems.zip" to old)
        assertEquals(listOf("/e/mix.wav", "/e/stems.zip"), ExportCleanup.staleFiles(files, emptySet(), now))
    }

    @Test fun keeps_files_that_a_job_or_project_still_refers_to() {
        val files = listOf("/e/mix.wav" to old, "/e/other.m4a" to old)
        assertEquals(listOf("/e/other.m4a"), ExportCleanup.staleFiles(files, setOf("/e/mix.wav"), now))
    }

    @Test fun keeps_young_files_so_a_render_in_progress_is_safe() {
        assertEquals(emptyList<String>(), ExportCleanup.staleFiles(listOf("/e/new.wav" to young), emptySet(), now))
    }

    @Test fun never_touches_project_archives_or_other_files() {
        val files = listOf("/e/project.onion" to old, "/e/notes.txt" to old)
        assertEquals(emptyList<String>(), ExportCleanup.staleFiles(files, emptySet(), now))
    }
}
