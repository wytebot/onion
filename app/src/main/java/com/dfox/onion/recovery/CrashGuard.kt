package com.dfox.onion.recovery

import android.app.Application
import com.dfox.onion.data.Project
import com.dfox.onion.data.ProjectStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Last-resort crash handling for Java/Kotlin exceptions. On an uncaught exception it writes a short report and saves
 * every project (the debounced autosave may be a few seconds behind), then lets the normal crash handling run.
 * The next launch tells the user their work was kept. Native (C++) crashes are not caught here; see READY-CHECKLIST.md.
 */
object CrashGuard {
    private const val REPORT = "last-crash.txt"
    private var installed = false

    @Synchronized
    fun install(app: Application, snapshot: () -> List<Project>) {
        if (installed) return
        installed = true
        val store = ProjectStore(app)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                File(app.filesDir, REPORT).writeText(
                    "time=${System.currentTimeMillis()}\nthread=${thread.name}\n${error.stackTraceToString()}",
                )
            }
            // Bounded: a crashing process must not hang on a slow disk.
            runCatching { runBlocking { withTimeoutOrNull(1_500) { snapshot().forEach { store.save(it) } } } }
            previous?.uncaughtException(thread, error)
        }
    }

    /** True once after a crash, so the user is told their work was kept. Clears the marker. */
    fun consumeCrashNotice(app: Application): Boolean {
        val f = File(app.filesDir, REPORT)
        if (!f.exists()) return false
        f.delete()
        return true
    }
}
