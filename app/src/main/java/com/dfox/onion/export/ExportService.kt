package com.dfox.onion.export

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dfox.onion.audio.AudioHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Runs queued exports in the background as a foreground service (dataSync), so an export keeps going after the user
 * leaves the app. It drains the queue one job at a time, then stops itself.
 */
class ExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ExportHub.init(applicationContext)
        ExportNotifications.ensureChannel(this)
        ServiceCompat.startForeground(
            this, ExportNotifications.PROGRESS_ID,
            ExportNotifications.progress(this, "Preparing export…"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        if (ExportHub.tryStartDrain()) scope.launch { drain() }
        return START_NOT_STICKY
    }

    private suspend fun drain() {
        try {
            AudioHost.awaitReady()
            while (true) {
                val job = ExportHub.claimNext()
                if (job == null) {
                    if (ExportHub.finishDrain()) break else continue
                }
                ExportNotifications.updateProgress(this, "Exporting ${job.projectName}…")
                val result = try {
                    ExportRunner.run(applicationContext, job)
                } catch (t: Throwable) {
                    job.copy(state = JobState.Failed, message = "Export failed: ${t.message ?: "unknown error"}")
                }
                ExportHub.update(job.id) { result }
                when (result.state) {
                    JobState.Ready -> ExportNotifications.ready(this, result)
                    JobState.Failed -> ExportNotifications.failed(this, result)
                    else -> Unit
                }
            }
        } finally {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    companion object {
        /** Starts the service to drain the queue. Call only while the app is in the foreground (Android's rule for starting foreground services). */
        fun start(ctx: android.content.Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, ExportService::class.java))
        }
    }
}
