package dev.roland.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.roland.recorder.transcribe.Transcript
import dev.roland.recorder.transcribe.TranscriptKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Keeps transcribing and improving going while the screen is off or another app is open. */
class BackgroundWorkService : Service() {
    private val scope = MainScope()
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val app get() = application as RecorderApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Transcribing and improving", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, NOTIFICATION, notification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "recorder:work").apply { acquire(6 * 60 * 60 * 1000L) }
        }
        if (watcher == null) watcher = scope.launch {
            combine(app.transcriptions.states, app.enhancer.working, ::current).distinctUntilChanged().collect {
                if (it != null) notifications.notify(NOTIFICATION, notification(it)) else stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** What is running, in whole percent, so the notification isn't updated too often. */
    private fun current(transcripts: Map<TranscriptKey, Transcript>, improving: Map<Long, Float>): Pair<String, Int?>? {
        improving.values.maxOrNull()?.let { return "Improving the sound" to (it * 100).toInt() }
        val working = transcripts.values.filterIsInstance<Transcript.Working>()
        val shown = working.firstOrNull { it.step != Transcript.Step.Waiting } ?: working.firstOrNull() ?: return null
        return shown.step.label to shown.progress?.let { (it * 100).toInt() }
    }

    /** Android limits how long this kind of work may run per day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        app.transcriptions.cancelAll()
        app.enhancer.cancelAll()
        stopSelf()
    }

    private fun notification(state: Pair<String, Int?>?): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_text)
            .setContentTitle(state?.first ?: "Working on a recording")
            .setProgress(100, state?.second ?: 0, state?.second == null)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "transcription"
        private const val NOTIFICATION = 2

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, BackgroundWorkService::class.java))
    }
}
