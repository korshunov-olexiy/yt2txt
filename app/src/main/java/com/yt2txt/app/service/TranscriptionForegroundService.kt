package com.yt2txt.app.service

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
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.yt2txt.app.MainActivity
import com.yt2txt.app.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ActiveJobNotificationState(
    val documentId: String? = null,
    val title: String = "",
    val stageText: String = "",
    val progress: Float? = null, // null = indeterminate
    val isRunning: Boolean = false
)

/**
 * Foreground service keeping long-running download, decoding, TinyASR transcription,
 * and Gemini batch translation alive with a progress notification and Stop action.
 */
class TranscriptionForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "yt2txt_processing"
        const val NOTIFICATION_ID = 1002
        const val ACTION_START_OR_UPDATE = "com.yt2txt.app.action.PROC_UPDATE"
        const val ACTION_USER_CANCEL = "com.yt2txt.app.action.PROC_CANCEL"

        private var lastUpdate = 0L

        @Volatile
        var onCancelRequested: (() -> Unit)? = null

        private val _jobState = MutableStateFlow(ActiveJobNotificationState())
        val jobState: StateFlow<ActiveJobNotificationState> = _jobState.asStateFlow()

        @Synchronized
        fun startOrUpdate(
            context: Context, docId: String, title: String, stageText: String,
            progress: Float?, immediate: Boolean
        ) {
            val first = !_jobState.value.isRunning
            val now = SystemClock.elapsedRealtime()
            if (!first && !immediate && now - lastUpdate < 750L) return
            lastUpdate = now
            _jobState.value = ActiveJobNotificationState(docId, title, stageText, progress, true)
            if (first) {
                try {
                    ContextCompat.startForegroundService(
                        context, Intent(context, TranscriptionForegroundService::class.java).setAction(ACTION_START_OR_UPDATE)
                    )
                } catch (_: IllegalStateException) {
                    // Background start restricted. The UI still observes the application job.
                } catch (_: SecurityException) {
                    // Notification unavailable.
                }
            }
        }

        @Synchronized
        fun stop(context: Context) {
            if (!_jobState.value.isRunning) return
            _jobState.value = ActiveJobNotificationState()
            context.stopService(Intent(context, TranscriptionForegroundService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_USER_CANCEL -> {
                onCancelRequested?.invoke()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_START_OR_UPDATE -> {
                val state = jobState.value
                if (!state.isRunning) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val notif = buildNotification(state.title, state.stageText, state.progress)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIFICATION_ID, notif)
                }
                if (!observing) {
                    observing = true
                    scope.launch {
                        jobState.collect { item ->
                            if (item.isRunning) {
                                val updated = buildNotification(item.title, item.stageText, item.progress)
                                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, updated)
                            }
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        onCancelRequested?.invoke()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(title: String, stage: String, progress: Float?): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, TranscriptionForegroundService::class.java).setAction(ACTION_USER_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title.ifBlank { getString(R.string.notif_processing_title) })
            .setContentText(stage)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.action_stop), cancelIntent)

        if (progress != null) {
            builder.setProgress(1000, (progress * 1000).toInt(), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.channel_processing_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_processing_desc)
        }
        nm.createNotificationChannel(channel)
    }
}
