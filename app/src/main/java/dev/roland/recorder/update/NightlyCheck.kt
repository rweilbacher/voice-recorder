package dev.roland.recorder.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import dev.roland.recorder.MainActivity
import dev.roland.recorder.R
import dev.roland.recorder.RecorderApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime

/** Looks for a new version every night and shows a notification if there is one. It installs nothing by itself. */
class NightlyCheck : JobService() {
    private val scope = MainScope()
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            (application as RecorderApp).updater.checkQuietly()?.let { UpdateNotice.available(this@NightlyCheck, it) }
            jobFinished(params, false)
            schedule(this@NightlyCheck) // Only now, because it would stop a job that is still running.
        }
        return true
    }

    /** Android ends the job early, for example when the connection is lost, and runs it again later. */
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB = 1
        private val TIME = LocalTime.of(3, 0)

        /** A repeating job can't be tied to the night, so each check plans the next one. */
        fun schedule(context: Context) {
            val job = JobInfo.Builder(JOB, ComponentName(context, NightlyCheck::class.java))
                .setMinimumLatency(untilNext(ZonedDateTime.now()).toMillis())
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            context.getSystemService(JobScheduler::class.java).schedule(job)
        }

        fun scheduleIfMissing(context: Context) {
            if (context.getSystemService(JobScheduler::class.java).getPendingJob(JOB) == null) schedule(context)
        }

        internal fun untilNext(now: ZonedDateTime): Duration {
            val today = now.with(TIME)
            return Duration.between(now, if (today > now) today else now.plusDays(1).with(TIME))
        }
    }
}

/** Hears from Android how an installation goes, and when a new version has taken over. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updater = (context.applicationContext as RecorderApp).updater
        when (intent.action) {
            ACTION_RESULT -> updater.onResult(
                intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java),
            )
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                UpdateNotice.clear(context)
                // The app closed itself for the update, so offer the way back.
                updater.onReplaced()?.let { UpdateNotice.installed(context, it) }
            }
        }
    }

    companion object {
        const val ACTION_RESULT = "dev.roland.recorder.UPDATE_RESULT"
    }
}

private object UpdateNotice {
    private const val CHANNEL = "updates"
    private const val NOTIFICATION = 3

    fun available(context: Context, version: String) = show(context, "Recorder $version is available", "Tap to open the app and update")
    fun installed(context: Context, version: String) = show(context, "Recorder $version is installed", "Tap to open it again")
    fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)

    private fun show(context: Context, title: String, text: String) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Updates", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification: Notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_update)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        notifications.notify(NOTIFICATION, notification)
    }
}
