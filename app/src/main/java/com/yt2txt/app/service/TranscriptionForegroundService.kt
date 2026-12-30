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
        const val ACTION_STOP_SERVICE = "com.yt2txt.app.action.PROC_STOP"
        const val ACTION_USER_CANCEL = "com.yt2txt.app.action.PROC_CANCEL"

        const val EXTRA_TITLE = "title"
        const val EXTRA_STAGE = "stage"
        const val EXTRA_PROGRESS = "progress"

        @Volatile
        var onCancelRequested: (() -> Unit)? = null

        private val _jobState = MutableStateFlow(ActiveJobNotificationState())
        val jobState: StateFlow<ActiveJobNotificationState> = _jobState.asStateFlow()

        fun startOrUpdate(context: Context, docId: String, title: String, stageText: String, progress: Float?) {
            _jobState.value = ActiveJobNotificationState(
                documentId = docId,
                title = title,
                stageText = stageText,
                progress = progress,
                isRunning = true
            )
            val intent = Intent(context, TranscriptionForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_STAGE, stageText)
                putExtra(EXTRA_PROGRESS, progress ?: -1f)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                // Fallback safely if background launch restricted on newer Android
            }
        }

        fun stop(context: Context) {
            _jobState.value = ActiveJobNotificationState(isRunning = false)
            try {
                context.startService(
                    Intent(context, TranscriptionForegroundService::class.java).setAction(ACTION_STOP_SERVICE)
                )
            } catch (_: Exception) {
            }
        }
    }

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
            ACTION_STOP_SERVICE -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_START_OR_UPDATE -> {
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { getString(R.string.notif_processing_title) }
                val stage = intent.getStringExtra(EXTRA_STAGE).orEmpty()
                val rawProgress = intent.getFloatExtra(EXTRA_PROGRESS, -1f)
                val progress = if (rawProgress >= 0f) rawProgress.coerceIn(0f, 1f) else null
                val notif = buildNotification(title, stage, progress)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIFICATION_ID, notif)
                }
            }
        }
        return START_NOT_STICKY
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
            .setContentTitle(title)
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
