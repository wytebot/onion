package com.dfox.onion.export

import java.io.File

/**
 * Deletes export files nothing refers to any more. A file is kept if a queue job or a project still points at it,
 * and if it is younger than [MIN_AGE_MS] (so a render in progress is never touched).
 * Only audio and zip exports are considered; the .onion project archives are never deleted here.
 */
object ExportCleanup {
    private val exportExtensions = setOf("wav", "mp3", "m4a", "zip")
    const val MIN_AGE_MS = 60L * 60 * 1000

    /** The rule, free of file-system access so it can be tested. Input is (absolute path, last modified ms). */
    fun staleFiles(files: List<Pair<String, Long>>, keep: Set<String>, now: Long, minAgeMs: Long = MIN_AGE_MS): List<String> =
        files.filter { (path, modified) ->
            path !in keep && path.substringAfterLast('.', "").lowercase() in exportExtensions && now - modified > minAgeMs
        }.map { it.first }

    fun sweep(dir: File, keep: Set<String>, now: Long = System.currentTimeMillis()) {
        val files = dir.listFiles()?.filter { it.isFile }?.map { it.absolutePath to it.lastModified() } ?: return
        for (path in staleFiles(files, keep, now)) File(path).delete()
    }
}
