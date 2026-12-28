package dev.roland.recorder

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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.roland.recorder.audio.Mic
import dev.roland.recorder.audio.RecordingState.Phase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/** Keeps recording while the screen is off or another app is open. */
class RecordingService : Service() {
    private val scope: CoroutineScope = MainScope()
    private var lastStartId = 0
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val engine get() = (application as RecorderApp).engine

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_STOP -> engine.stop()
            ACTION_START -> begin(Mic.valueOf(intent.getStringExtra(EXTRA_MIC)!!))
        }
        return START_NOT_STICKY
    }

    private fun begin(mic: Mic) {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        ServiceCompat.startForeground(this, NOTIFICATION, notification(Phase.Starting, 0), type)
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "recorder:recording").apply { acquire(12 * 60 * 60 * 1000L) }
        }
        engine.start(mic)
        watcher?.cancel()
        watcher = scope.launch {
            val saves = (application as RecorderApp).saver.saves
            combine(engine.state, saves) { state, list -> state to list.any { it.savedId == null } }
                .distinctUntilChangedBy { (state, saving) -> state.phase to saving }.collect { (state, saving) ->
                if (state.phase == Phase.Idle && !saving) {
                    ServiceCompat.stopForeground(this@RecordingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf(lastStartId)
                } else {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(state.phase, state.elapsedMs))
                }
            }
        }
    }

    private fun notification(phase: Phase, elapsedMs: Long): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val title = when (phase) {
            Phase.Paused -> "Paused"
            Phase.Idle -> "Saving recording"
            Phase.Starting -> "Starting"
            else -> "Recording"
        }
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setUsesChronometer(phase == Phase.Recording)
            .setShowWhen(phase == Phase.Recording)
            .setWhen(System.currentTimeMillis() - elapsedMs)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (phase != Phase.Idle) builder.addAction(R.drawable.ic_stop, "Stop and save", stop)
        return builder.build()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val NOTIFICATION = 1
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_MIC = "mic"

        fun start(context: Context, mic: Mic) {
            ContextCompat.startForegroundService(
                context, Intent(context, RecordingService::class.java).setAction(ACTION_START).putExtra(EXTRA_MIC, mic.name),
            )
        }
    }
}
