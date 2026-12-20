package com.dfox.onion.export

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dfox.onion.audio.AudioHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs queued exports in the background as a foreground service (dataSync), so an export keeps going after the user
 * leaves the app. It drains the queue one job at a time, then stops itself.
 *
 * If Android refuses to run it (started from the background) or stops it for its time limit, nothing is lost: the
 * jobs stay queued, the job that was rendering goes back to the queue, and the user is told to open Onion to finish.
 */
class ExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var drainJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ExportHub.init(applicationContext)
        ExportNotifications.ensureChannel(this)
        try {
            ServiceCompat.startForeground(
                this, ExportNotifications.PROGRESS_ID,
                ExportNotifications.progress(this, "Preparing export…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (Android 12+) is a subclass. Nothing ran, so the jobs stay queued.
            ExportNotifications.deferred(this)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (ExportHub.tryStartDrain()) drainJob = scope.launch { drain() }
        return START_NOT_STICKY
    }

    /** Android 14+ stops a dataSync service after its time limit. Keep the export queued and let the user resume it. */
    @RequiresApi(34)
    override fun onTimeout(startId: Int, fgsType: Int) {
        drainJob?.cancel()
        ExportHub.pauseDrain()
        ExportNotifications.deferred(this)
        stopSelf(startId)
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
                } catch (c: CancellationException) {
                    throw c   // stopped by the system: the job is re-queued by ExportHub.pauseDrain, not marked failed
                } catch (t: Throwable) {
                    job.copy(state = JobState.Failed, message = "Export failed: ${t.message ?: "unknown error"}")
                }
                val finished = publishIfAsked(result)
                ExportHub.update(job.id) { finished }
                when (finished.state) {
                    JobState.Ready -> ExportNotifications.ready(this, finished)
                    JobState.Failed -> ExportNotifications.failed(this, finished)
                    else -> Unit
                }
            }
        } finally {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** Copies a finished render into Music or Downloads when the job asked for it. The file in app storage stays, so Share still works if this fails. */
    private suspend fun publishIfAsked(job: ExportJob): ExportJob {
        val f = job.file?.let { java.io.File(it) }
        if (job.state != JobState.Ready || !job.publish || f == null) return job
        val uri = withContext(Dispatchers.IO) { MediaStorePublisher.publish(applicationContext, f, job.projectName, job.format, job.stems) }
        return if (uri != null) job.copy(savedUri = uri.toString()) else job
    }

    companion object {
        /**
         * Starts the service to drain the queue. Call only while the app is in the foreground. If Android refuses the start
         * (the app was already in the background, e.g. after a network check), the job stays queued and the user is told.
         */
        fun start(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, ExportService::class.java))
            } catch (e: IllegalStateException) {
                ExportNotifications.deferred(ctx)
            }
        }
    }
}
