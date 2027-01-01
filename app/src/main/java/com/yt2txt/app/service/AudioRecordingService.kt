package com.yt2txt.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.yt2txt.app.MainActivity
import com.yt2txt.app.Yt2TxtApplication
import com.yt2txt.app.R
import com.yt2txt.app.audio.WavFileWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.sqrt

enum class RecordingPhase {
    IDLE,
    RECORDING,
    PAUSED,
    FINISHED,
    ERROR
}

data class RecordingState(
    val phase: RecordingPhase = RecordingPhase.IDLE,
    val elapsedMs: Long = 0L,
    val amplitude: Float = 0f,
    val outputFilePath: String? = null,
    val documentId: String? = null,
    val errorMessage: String? = null,
    val warningMessage: String? = null
)

class AudioRecordingService : Service() {

    companion object {
        const val CHANNEL_ID = "yt2txt_recording"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.yt2txt.app.action.REC_START"
        const val ACTION_PAUSE = "com.yt2txt.app.action.REC_PAUSE"
        const val ACTION_RESUME = "com.yt2txt.app.action.REC_RESUME"
        const val ACTION_FINISH = "com.yt2txt.app.action.REC_FINISH"
        const val ACTION_CANCEL = "com.yt2txt.app.action.REC_CANCEL"
        const val ACTION_OPEN = "com.yt2txt.app.action.OPEN_RECORDING"
        const val EXTRA_OUTPUT_PATH = "output_path"

        private const val MIN_FREE_BYTES = 50L * 1024L * 1024L
        private const val SAMPLE_RATE = 16_000

        private val _state = MutableStateFlow(RecordingState())
        val state: StateFlow<RecordingState> = _state.asStateFlow()

        fun resetState() {
            _state.value = RecordingState()
        }

        fun start(context: Context, outputFile: File, language: String) {
            val intent = Intent(context, AudioRecordingService::class.java).apply {
                action = ACTION_START
                putExtra("language", language)
                putExtra(EXTRA_OUTPUT_PATH, outputFile.absolutePath)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pause(context: Context) {
            context.startService(Intent(context, AudioRecordingService::class.java).setAction(ACTION_PAUSE))
        }

        fun resume(context: Context) {
            context.startService(Intent(context, AudioRecordingService::class.java).setAction(ACTION_RESUME))
        }

        fun finish(context: Context) {
            context.startService(Intent(context, AudioRecordingService::class.java).setAction(ACTION_FINISH))
        }

        fun cancelRecording(context: Context) {
            context.startService(Intent(context, AudioRecordingService::class.java).setAction(ACTION_CANCEL))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var language = "auto"
    @Volatile private var finalizing = false
    private var recordingJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var wavWriter: WavFileWriter? = null
    private var currentFile: File? = null
    @Volatile
    private var isPaused: Boolean = false
    private var audioFocusRequest: AudioFocusRequest? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (_state.value.phase == RecordingPhase.RECORDING) {
                    pauseInternal("Запис призупинено через переривання аудіо.")
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (finalizing) return START_NOT_STICKY
        if (intent?.action != ACTION_START && currentFile == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_START -> {
                if (currentFile != null) return START_NOT_STICKY
                language = intent.getStringExtra("language") ?: "auto"
                val path = intent.getStringExtra(EXTRA_OUTPUT_PATH)
                if (path != null) {
                    startRecording(File(path))
                } else {
                    stopSelf()
                }
            }
            ACTION_PAUSE -> pauseInternal(null)
            ACTION_RESUME -> resumeInternal()
            ACTION_FINISH -> finishRecording()
            ACTION_CANCEL -> finishRecording(discard = true)
        }
        return START_NOT_STICKY
    }

    private fun startRecording(outputFile: File) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _state.value = RecordingState(
                phase = RecordingPhase.ERROR,
                errorMessage = "Немає дозволу на використання мікрофона."
            )
            stopSelf()
            return
        }

        if (!hasEnoughStorage(outputFile.parentFile ?: filesDir)) {
            _state.value = RecordingState(
                phase = RecordingPhase.ERROR,
                errorMessage = "Недостатньо вільного місця на пристрої для запису (потрібно щонайменше 50 МБ)."
            )
            stopSelf()
            return
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            _state.value = RecordingState(
                phase = RecordingPhase.ERROR,
                errorMessage = "Аудіопристрій не підтримує запис 16 кГц моно."
            )
            stopSelf()
            return
        }

        val bufferSize = maxOf(minBuf * 2, SAMPLE_RATE / 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (se: SecurityException) {
            _state.value = RecordingState(
                phase = RecordingPhase.ERROR,
                errorMessage = "Дозвіл на мікрофон відкликано."
            )
            stopSelf()
            return
        } catch (e: Exception) {
            _state.value = RecordingState(
                phase = RecordingPhase.ERROR,
                errorMessage = "Мікрофон зайнятий іншим застосунком або недоступний."
            )
            stopSelf()
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            _state.value = RecordingState(
                phase = RecordingPhase.ERROR,
                errorMessage = "Не вдалося ініціалізувати мікрофон. Можливо, його використовує інший застосунок."
            )
            stopSelf()
            return
        }

        outputFile.parentFile?.mkdirs()
        currentFile = outputFile
        audioRecord = recorder
        wavWriter = WavFileWriter(outputFile, SAMPLE_RATE, 1, 16)
        isPaused = false

        requestAudioFocus()
        startForegroundCompat(buildNotification(paused = false, elapsedMs = 0L))

        try {
            recorder.startRecording()
        } catch (e: Exception) {
            recorder.release()
            audioRecord = null
            wavWriter?.abortAndDelete()
            wavWriter = null
            currentFile = null
            abandonAudioFocus()
            _state.value = RecordingState(
                phase = RecordingPhase.ERROR,
                errorMessage = "Не вдалося почати запис: мікрофон зайнятий."
            )
            stopSelf()
            return
        }

        _state.value = RecordingState(
            phase = RecordingPhase.RECORDING,
            elapsedMs = 0L,
            amplitude = 0f,
            outputFilePath = outputFile.absolutePath
        )

        recordingJob = serviceScope.launch {
            val readBuffer = ShortArray(1600) // 100 ms at 16 kHz
            var lastSpaceCheckMs = 0L
            var lastNotifUpdateMs = 0L

            try {
                while (isActive) {
                    if (isPaused) {
                        kotlinx.coroutines.delay(80L)
                        continue
                    }
                    val rec = audioRecord ?: break
                    val read = rec.read(readBuffer, 0, readBuffer.size)
                    if (read > 0) {
                        val writer = wavWriter ?: break
                        writer.writePcm16(readBuffer, read)
                        val elapsed = writer.totalDurationMs()
                        val rms = computeRmsNormalized(readBuffer, read)

                        if (finalizing || isPaused) continue
                        _state.value = _state.value.copy(
                            phase = RecordingPhase.RECORDING,
                            elapsedMs = elapsed,
                            amplitude = rms,
                            warningMessage = null
                        )

                        if (elapsed - lastNotifUpdateMs >= 1000L) {
                            lastNotifUpdateMs = elapsed
                            updateNotification(paused = false, elapsedMs = elapsed)
                        }
                        if (elapsed - lastSpaceCheckMs >= 5000L) {
                            lastSpaceCheckMs = elapsed
                            if (!hasEnoughStorage(outputFile.parentFile ?: filesDir)) {
                                pauseInternal("Залишилось мало вільного місця. Запис призупинено — завершіть його, щоб зберегти.")
                            }
                        }
                    } else if (read == AudioRecord.ERROR_DEAD_OBJECT || read == AudioRecord.ERROR_INVALID_OPERATION) {
                        pauseInternal("Запис перервано системою або іншим застосунком.")
                    }
                }
            } catch (e: Exception) {
                if (isActive) {
                    launch(Dispatchers.Main) { finishRecording() }
                }
            }
        }
    }

    private fun pauseInternal(warning: String?) {
        if (finalizing || _state.value.phase != RecordingPhase.RECORDING) return
        isPaused = true
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        val elapsed = wavWriter?.totalDurationMs() ?: _state.value.elapsedMs
        _state.value = _state.value.copy(
            phase = RecordingPhase.PAUSED,
            amplitude = 0f,
            elapsedMs = elapsed,
            warningMessage = warning
        )
        updateNotification(paused = true, elapsedMs = elapsed)
    }

    private fun resumeInternal() {
        if (finalizing || _state.value.phase != RecordingPhase.PAUSED) return
        val file = currentFile
        if (file != null && !hasEnoughStorage(file.parentFile ?: filesDir)) {
            _state.value = _state.value.copy(
                warningMessage = "Недостатньо вільного місця для продовження запису."
            )
            return
        }
        try {
            audioRecord?.startRecording()
            isPaused = false
            _state.value = _state.value.copy(
                phase = RecordingPhase.RECORDING,
                warningMessage = null
            )
            updateNotification(paused = false, elapsedMs = _state.value.elapsedMs)
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                warningMessage = "Не вдалося відновити мікрофон: ${e.message}"
            )
        }
    }

    private fun finishRecording(discard: Boolean = false) {
        if (finalizing) return
        val file = currentFile ?: return
        val writer = wavWriter ?: return
        val reader = recordingJob
        val recorder = audioRecord
        val app = application as Yt2TxtApplication
        finalizing = true
        reader?.cancel()
        abandonAudioFocus()
        // The application owns finalization even if the screen or service is destroyed.
        app.appScope.launch(Dispatchers.IO) {
            try {
                runCatching { recorder?.stop() }
                reader?.join()
                runCatching { recorder?.release() }
                if (discard) {
                    writer.abortAndDelete()
                    _state.value = RecordingState()
                } else {
                    val elapsed = writer.finish()
                    check(file.isFile && file.length() > 44L) { "Мікрофон не записав звуку." }
                    val id = app.jobOrchestrator.registerRecording(file, elapsed, language)
                    _state.value = RecordingState(
                        phase = RecordingPhase.FINISHED, elapsedMs = elapsed,
                        outputFilePath = file.absolutePath, documentId = id
                    )
                }
            } catch (e: Exception) {
                _state.value = RecordingState(
                    phase = RecordingPhase.ERROR, outputFilePath = file.absolutePath,
                    errorMessage = "Не вдалося зберегти запис: ${e.message}"
                )
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun computeRmsNormalized(buf: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = buf[i] / 32768.0
            sumSq += s * s
        }
        val rms = sqrt(sumSq / count.toDouble()).toFloat()
        return (rms * 3.5f).coerceIn(0f, 1f)
    }

    private fun hasEnoughStorage(dir: File): Boolean {
        return try {
            dir.mkdirs()
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes >= MIN_FREE_BYTES
        } catch (_: Exception) {
            true
        }
    }

    private fun requestAudioFocus() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
        audioFocusRequest = req
        am.requestAudioFocus(req)
    }

    private fun abandonAudioFocus() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        audioFocusRequest = null
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(paused: Boolean, elapsedMs: Long) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(paused, elapsedMs))
    }

    private fun buildNotification(paused: Boolean, elapsedMs: Long): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).setAction(ACTION_OPEN).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AudioRecordingService::class.java).setAction(ACTION_FINISH),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val toggleAction = if (paused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = if (paused) getString(R.string.action_resume) else getString(R.string.action_pause)
        val toggleIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, AudioRecordingService::class.java).setAction(toggleAction),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sec = elapsedMs / 1000L
        val formatted = "%02d:%02d".format(sec / 60L, sec % 60L)
        val title = if (paused) getString(R.string.notif_recording_paused) else getString(R.string.notif_recording_title)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(formatted)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, toggleLabel, toggleIntent)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.channel_recording_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_recording_desc)
        }
        nm.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        finishRecording()
        serviceScope.cancel()
        super.onDestroy()
    }
}
