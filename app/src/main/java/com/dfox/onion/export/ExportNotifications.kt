package com.dfox.onion.export

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.dfox.onion.MainActivity

object ExportNotifications {
    private const val CHANNEL = "exports"
    const val PROGRESS_ID = 4101
    const val DEFERRED_ID = 4102

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Exports", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress and results of background exports"
            })
        }
    }

    private fun base(ctx: Context, projectId: String? = null): NotificationCompat.Builder {
        // With a project id, tapping opens that project's Review screen through the onion://project link.
        val target = if (projectId != null) Intent(Intent.ACTION_VIEW, Uri.parse("onion://project/$projectId")).setClass(ctx, MainActivity::class.java)
            else Intent(ctx, MainActivity::class.java)
        val open = PendingIntent.getActivity(
            ctx, projectId?.hashCode() ?: 0, target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
    }

    /** The notification the foreground service must show while it works. */
    fun progress(ctx: Context, text: String): Notification =
        base(ctx).setContentTitle("Onion export").setContentText(text).setOngoing(true).build()

    @SuppressLint("MissingPermission")
    fun updateProgress(ctx: Context, text: String) {
        if (canPost(ctx)) NotificationManagerCompat.from(ctx).notify(PROGRESS_ID, progress(ctx, text))
    }

    @SuppressLint("MissingPermission")
    fun ready(ctx: Context, job: ExportJob) {
        if (!canPost(ctx)) return
        val n = base(ctx, job.projectId).setContentTitle("Export ready").setContentText(if (job.savedUri != null) "${job.projectName} was saved to ${PublishNames.placeLabel(job.stems)}." else "${job.projectName} is ready. Open Onion to share or save it.").setAutoCancel(true).build()
        NotificationManagerCompat.from(ctx).notify(job.id.hashCode(), n)
    }

    /** Shown when a queued export could not run in the background: Android refused the start, or stopped the service for its time limit. The job stays queued. */
    @SuppressLint("MissingPermission")
    fun deferred(ctx: Context) {
        ensureChannel(ctx)
        if (!canPost(ctx)) return
        val n = base(ctx).setContentTitle("Export paused").setContentText("Open Onion to finish your export.").setAutoCancel(true).build()
        NotificationManagerCompat.from(ctx).notify(DEFERRED_ID, n)
    }

    @SuppressLint("MissingPermission")
    fun failed(ctx: Context, job: ExportJob) {
        if (!canPost(ctx)) return
        val n = base(ctx, job.projectId).setContentTitle("Export failed").setContentText("${job.projectName}: ${job.message ?: "try again from Review"}").setAutoCancel(true).build()
        NotificationManagerCompat.from(ctx).notify(job.id.hashCode(), n)
    }

    /** Android 13+ needs the POST_NOTIFICATIONS grant. Without it the export still runs; the notices are just hidden. */
    private fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}
