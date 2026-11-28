package com.mephilia.gallery.ui.editor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mephilia.gallery.ExternalActivity
import com.mephilia.gallery.R
import com.mephilia.gallery.ui.components.failureCause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/** Channel of the GIF creation notifications. */
private const val CHANNEL_ID = "gif_exports"

/** Id of the progress notification, which keeps the service in the foreground. */
private const val PROGRESS_NOTIFICATION_ID = 1

/** Ids of the result notifications follow the job's id, after this. */
private const val RESULT_NOTIFICATION_BASE = 1000

/** Starts following a job, given by [EXTRA_JOB_ID]. */
private const val ACTION_FOLLOW = "com.mephilia.gallery.action.FOLLOW_GIF"

/** Cancels the job given by [EXTRA_JOB_ID]. */
private const val ACTION_CANCEL = "com.mephilia.gallery.action.CANCEL_GIF"

/** The job's id, in the service's intents. */
private const val EXTRA_JOB_ID = "job"

/** Converts a progress fraction to a percentage. */
private const val PERCENT = 100

/** Request code of the notifications' actions, made unique per job by adding its id. */
private const val CANCEL_REQUEST_BASE = 2000

/**
 * Keeps GIF exports going while the app is in the background, and shows their progress in a notification with a
 * cancel button. When one is done, a notification opens the GIF; when it fails, one says why. The service stops
 * once no export is left.
 *
 * It's a foreground service of the "media processing" type (Android 15 and later), or "data sync" on Android 14,
 * which has no media processing type.
 */
class GifExportService : Service() {
    /** Follows the jobs; cancelled when the service stops. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** The jobs followed, by id. */
    private val followed = LinkedHashSet<Int>()

    /** Shows the notifications. */
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.gif_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getIntExtra(EXTRA_JOB_ID, -1) ?: -1
        val job = GifJobs.get(id)
        when (intent?.action) {
            ACTION_CANCEL -> job?.cancel()
            ACTION_FOLLOW -> if (job != null && followed.add(id)) {
                goForeground(progressNotification(job, 0f))
                follow(job)
            }
        }
        if (followed.isEmpty()) stopSelf(startId)
        return START_NOT_STICKY
    }

    /** Shows [job]'s progress until it ends, then its result. */
    private fun follow(job: GifJob) {
        scope.launch {
            job.state
                .takeWhile { it is GifJobState.Working }
                .map { ((it as GifJobState.Working).progress * PERCENT).toInt() }
                .distinctUntilChanged()
                .collect { percent -> notifications.notify(PROGRESS_NOTIFICATION_ID, progressNotification(job, percent.toFloat() / PERCENT)) }
            finish(job)
        }
    }

    /** Shows how [job] ended, forgets it, and stops the service if it was the last one. */
    private fun finish(job: GifJob) {
        resultNotification(job)?.let { notifications.notify(RESULT_NOTIFICATION_BASE + job.id, it) }
        GifJobs.forget(job.id)
        followed.remove(job.id)
        if (followed.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            GifJobs.get(followed.first())?.let { notifications.notify(PROGRESS_NOTIFICATION_ID, progressNotification(it, 0f)) }
        }
    }

    /** Puts the service in the foreground with [notification], with the type this Android version needs. */
    private fun goForeground(notification: Notification) {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ->
                startForeground(PROGRESS_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                startForeground(PROGRESS_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> startForeground(PROGRESS_NOTIFICATION_ID, notification)
        }
    }

    /** The ongoing notification of [job] at [progress], with a cancel button. */
    private fun progressNotification(job: GifJob, progress: Float): Notification {
        val cancel = PendingIntent.getService(
            this, CANCEL_REQUEST_BASE + job.id,
            Intent(this, GifExportService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_JOB_ID, job.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_gif)
            .setContentTitle(getString(R.string.gif_creating))
            .setContentText(job.videoName)
            .setProgress(PERCENT, (progress * PERCENT).toInt(), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.action_cancel), cancel)
            .build()
    }

    /** The notification of how [job] ended: the GIF to open, or why it failed; none if it was cancelled. */
    private fun resultNotification(job: GifJob): Notification? {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID).setSmallIcon(R.drawable.ic_notification_gif).setAutoCancel(true)
        return when (val state = job.state.value) {
            is GifJobState.Done -> {
                val open = Intent(Intent.ACTION_VIEW).setDataAndType(state.uri, GIF_MIME).setClass(this, ExternalActivity::class.java)
                builder
                    .setContentTitle(getString(R.string.gif_saved_title))
                    .setContentText(state.name)
                    .setContentIntent(PendingIntent.getActivity(this, job.id, open, PendingIntent.FLAG_IMMUTABLE))
                    .build()
            }
            is GifJobState.Failed -> builder
                .setContentTitle(getString(R.string.gif_failed))
                .setContentText(getString(state.error.failureCause().message))
                .build()
            else -> null
        }
    }

    /**
     * Android 15 and later give media processing a limited time (6 hours in all per day); when it's used up, the
     * exports still running are cancelled with a message and the service stops, rather than Android closing the app.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        followed.mapNotNull(GifJobs::get).forEach { job ->
            job.cancel()
            notifications.notify(
                RESULT_NOTIFICATION_BASE + job.id,
                NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification_gif)
                    .setContentTitle(getString(R.string.gif_failed))
                    .setContentText(getString(R.string.gif_timed_out))
                    .setAutoCancel(true)
                    .build(),
            )
            GifJobs.forget(job.id)
        }
        followed.clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** Makes the service follow [job] in the background, in a notification. */
        fun follow(context: Context, job: GifJob) {
            job.inBackground = true
            ContextCompat.startForegroundService(
                context,
                Intent(context, GifExportService::class.java).setAction(ACTION_FOLLOW).putExtra(EXTRA_JOB_ID, job.id),
            )
        }
    }
}
