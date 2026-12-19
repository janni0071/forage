package forage.android

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import forage.app.NewUpload
import forage.app.UploadNotices
import kotlinx.coroutines.launch

/**
 * New uploads of those followed with a bell, as Android notifications: one per video, with its
 * picture, opening it in Forage when tapped. A job the system runs about every half hour looks for
 * them with Forage closed, while anyone has a bell ([UploadCheckJob]).
 */
class AndroidUploadNotices(
    private val context: Context,
    /** Asks for notifications on the screen showing (Android wants an activity for that); null without one. */
    private val asker: () -> (((Boolean) -> Unit) -> Unit)?,
) : UploadNotices {
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    override val allowed: Boolean
        get() = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    override fun ask(answer: (Boolean) -> Unit) {
        if (allowed) return answer(true)
        val prompt = asker()
        // Only while it hasn't been refused for good: after that, only the system's settings can.
        if (prompt == null || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            return answer(false)
        }
        prompt { answer(allowed) }
    }

    override fun show(uploads: List<NewUpload>) {
        if (!allowed) return
        channel()
        val shown = uploads.take(MAX_AT_ONCE)
        for (upload in shown) {
            val picture = upload.pictureUrl?.let(::download)
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                // The video's title first, as the line to read; who it's by under it.
                .setContentTitle(upload.video.title)
                .setContentText(upload.creator)
                .setGroup(GROUP)
                .setAutoCancel(true)
                .setContentIntent(opening(upload))
                .apply {
                    upload.video.uploadedAt?.let { setWhen(it.toEpochMilli()).setShowWhen(true) }
                    if (picture != null) {
                        setLargeIcon(picture)
                        style = Notification.BigPictureStyle().bigPicture(picture).bigLargeIcon(null as android.graphics.Bitmap?)
                    }
                }
                .build()
            manager.notify(upload.video.id.toString().hashCode(), notification)
        }
        // Several at once: Android bundles them under a summary.
        if (shown.size > 1) {
            manager.notify(
                SUMMARY_ID,
                Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle("New uploads")
                    .setContentText(shown.joinToString(", ") { it.creator })
                    .setGroup(GROUP)
                    .setGroupSummary(true)
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    /** The video's link, handed to Forage as a link from elsewhere would be: its page opens. */
    private fun opening(upload: NewUpload): PendingIntent {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(upload.link), context, MainActivity::class.java)
        return PendingIntent.getActivity(
            context, upload.video.id.toString().hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun channel() {
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "New uploads", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When someone you follow with a bell uploads a video"
            },
        )
    }

    private fun download(url: String): android.graphics.Bitmap? = runCatching {
        val connection = java.net.URI(url).toURL().openConnection().apply {
            connectTimeout = 10_000
            readTimeout = 10_000
        }
        connection.getInputStream().use { BitmapFactory.decodeStream(it) }
    }.getOrNull()

    override fun checkInBackground(on: Boolean) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (!on) {
            scheduler.cancel(JOB_ID)
            return
        }
        if (scheduler.getPendingJob(JOB_ID) != null) return
        scheduler.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(context, UploadCheckJob::class.java))
                .setPeriodic(CHECK_EVERY_MILLIS, CHECK_FLEX_MILLIS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build(),
        )
    }

    companion object {
        const val CHANNEL = "uploads"
        private const val GROUP = "forage.uploads"
        private const val SUMMARY_ID = 1
        private const val JOB_ID = 7_301
        private const val MAX_AT_ONCE = 5
        private const val CHECK_EVERY_MILLIS = 30 * 60 * 1000L
        private const val CHECK_FLEX_MILLIS = 10 * 60 * 1000L
    }
}

/**
 * The check for new uploads of those with a bell, as the system runs it now and then. Starting
 * Forage for it loads the library, not the recommendation models (those wait for the screens).
 */
class UploadCheckJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as ForageApp
        val model = app.model ?: return false
        app.scope.launch {
            try {
                app.ready()
                model.checkBells()
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
