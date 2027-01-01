package com.yt2txt.app.network

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class YtDlpUpdateChannel {
    STABLE,
    NIGHTLY
}

data class YtDlpUpdateResult(
    val updated: Boolean,
    val version: String?,
    val message: String
)

class YtDlpException(message: String, cause: Throwable? = null) : Exception(message, cause)

interface MediaExtractorAdapter {
    suspend fun ensureInitialized()
    suspend fun getVersion(): String?
    suspend fun update(channel: YtDlpUpdateChannel): YtDlpUpdateResult
    suspend fun downloadAudio(
        url: String,
        targetDir: File,
        onProgress: (Float?) -> Unit,
        preferVideo: Boolean = false
    ): DownloadedMedia
}

/**
 * Embedded yt-dlp adapter backed by youtubedl-android (no Termux required).
 * - Downloads a single best audio stream (--no-playlist) directly into private storage.
 * - Supports in-app yt-dlp updates (Stable / Nightly) without rebuilding the APK.
 * - Kills the child process cleanly on coroutine cancellation.
 */
class YtDlpAdapter(
    private val context: Context
) : MediaExtractorAdapter {

    private val initMutex = Mutex()
    private val downloadExecutor = Executors.newCachedThreadPool()
    @Volatile
    private var initialized: Boolean = false

    override suspend fun ensureInitialized() {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return@withLock
            withContext(Dispatchers.IO) {
                try {
                    YoutubeDL.getInstance().init(context.applicationContext)
                    initialized = true
                } catch (e: Exception) {
                    throw YtDlpException("Не вдалося ініціалізувати вбудований yt-dlp: ${e.message}", e)
                }
            }
        }
    }

    override suspend fun getVersion(): String? {
        ensureInitialized()
        return withContext(Dispatchers.IO) {
            try {
                YoutubeDL.getInstance().version(context.applicationContext)
            } catch (_: Exception) {
                null
            }
        }
    }

    override suspend fun update(channel: YtDlpUpdateChannel): YtDlpUpdateResult {
        ensureInitialized()
        return withContext(Dispatchers.IO) {
            val ytChannel = when (channel) {
                YtDlpUpdateChannel.STABLE -> YoutubeDL.UpdateChannel.STABLE
                YtDlpUpdateChannel.NIGHTLY -> YoutubeDL.UpdateChannel.NIGHTLY
            }
            try {
                val status = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, ytChannel)
                val ver = YoutubeDL.getInstance().version(context.applicationContext)
                when (status) {
                    YoutubeDL.UpdateStatus.DONE -> YtDlpUpdateResult(
                        updated = true,
                        version = ver,
                        message = "yt-dlp успішно оновлено${if (!ver.isNullOrBlank()) " до версії $ver" else ""}."
                    )
                    YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> YtDlpUpdateResult(
                        updated = false,
                        version = ver,
                        message = "Вже встановлено актуальну версію yt-dlp${if (!ver.isNullOrBlank()) " ($ver)" else ""}."
                    )
                    null -> YtDlpUpdateResult(
                        updated = false,
                        version = ver,
                        message = "Перевірку оновлень yt-dlp завершено."
                    )
                }
            } catch (e: Exception) {
                throw YtDlpException("Не вдалося оновити yt-dlp: ${e.message ?: e.javaClass.simpleName}", e)
            }
        }
    }

    override suspend fun downloadAudio(
        url: String,
        targetDir: File,
        onProgress: (Float?) -> Unit,
        preferVideo: Boolean
    ): DownloadedMedia = withContext(Dispatchers.IO) {
        ensureInitialized()
        targetDir.mkdirs()

        val processId = "yt2txt_${UUID.randomUUID()}"
        val workPrefix = "ytdlp_${System.currentTimeMillis()}"
        val outputTemplate = File(targetDir, "$workPrefix.%(ext)s").absolutePath

        val formatSelector = if (preferVideo) {
            // Single muxed video+audio stream (no ffmpeg merge required), with audio fallback for audio-only sites
            "best[ext=mp4][vcodec!=none][acodec!=none]/best[vcodec!=none][acodec!=none]/best[ext=mp4]/bestaudio[ext=m4a]/best"
        } else {
            // Prefer audio-only or muxed MP4 streams decodable natively by MediaCodec (no ffmpeg needed)
            "bestaudio[ext=m4a]/bestaudio[ext=webm]/bestaudio[ext=mp3]/bestaudio[ext=ogg]/bestaudio/best[ext=mp4]/best"
        }

        val request = YoutubeDLRequest(url).apply {
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--socket-timeout", "25")
            addOption("--max-filesize", "500M")
            addOption("-f", formatSelector)
            addOption("-o", outputTemplate)
            addOption("--print", "before_dl:YT2TXT_TITLE:%(title)s")
            addOption("--print", "before_dl:YT2TXT_DURATION:%(duration)s")
            addOption("--print", "after_move:YT2TXT_FILE:%(filepath)s")
        }

        try {
            val response = suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation {
                    try {
                        YoutubeDL.getInstance().destroyProcessById(processId)
                    } catch (_: Exception) {
                    }
                }
                downloadExecutor.execute {
                    try {
                        val res = YoutubeDL.getInstance().execute(request, processId) { progress, _, _ ->
                            if (cont.isActive) {
                                if (progress >= 0f) {
                                    onProgress((progress / 100f).coerceIn(0f, 1f))
                                } else {
                                    onProgress(null)
                                }
                            }
                        }
                        if (cont.isActive) cont.resume(res)
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWithException(t)
                    }
                }
            }

            val lines = response.out.orEmpty().lines().map { it.trim() }
            val fallbackTitle = url.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: "Медіа з інтернету"
            val title = lines.lastOrNull { it.startsWith("YT2TXT_TITLE:") }
                ?.removePrefix("YT2TXT_TITLE:")
                ?.trim()
                ?.takeIf { it.isNotBlank() && it != "NA" }
                ?: fallbackTitle
            val durationSec = lines.lastOrNull { it.startsWith("YT2TXT_DURATION:") }
                ?.removePrefix("YT2TXT_DURATION:")
                ?.trim()
                ?.toDoubleOrNull()
                ?.toLong()
                ?.takeIf { it > 0L }
            val filePath = lines.lastOrNull { it.startsWith("YT2TXT_FILE:") }
                ?.removePrefix("YT2TXT_FILE:")
                ?.trim()
                ?.takeIf { it.isNotBlank() }

            val downloadedFile = if (filePath != null) {
                File(filePath)
            } else {
                targetDir.listFiles()
                    ?.firstOrNull { it.name.startsWith(workPrefix) && !it.name.endsWith(".part") }
            }

            if (downloadedFile == null || !downloadedFile.isFile || downloadedFile.length() <= 0L) {
                throw YtDlpException(
                    "yt-dlp не створив аудіофайл. Перевірте посилання або оновіть yt-dlp у Налаштуваннях."
                )
            }

            val inferredMime = when (downloadedFile.extension.lowercase()) {
                "mp4", "m4v" -> "video/mp4"
                "webm" -> if (preferVideo) "video/webm" else "audio/webm"
                "mkv" -> "video/x-matroska"
                "mov" -> "video/quicktime"
                "m4a" -> "audio/mp4"
                "mp3" -> "audio/mpeg"
                "ogg", "opus" -> "audio/ogg"
                "wav" -> "audio/wav"
                "flac" -> "audio/flac"
                else -> null
            }

            DownloadedMedia(
                file = downloadedFile,
                title = title,
                mimeType = inferredMime,
                durationSec = durationSec
            )
        } catch (ce: CancellationException) {
            YoutubeDL.getInstance().destroyProcessById(processId)
            cleanupPartialFiles(targetDir, workPrefix)
            throw ce
        } catch (e: YtDlpException) {
            cleanupPartialFiles(targetDir, workPrefix)
            throw e
        } catch (e: Exception) {
            cleanupPartialFiles(targetDir, workPrefix)
            val raw = e.message.orEmpty()
            val friendly = when {
                raw.contains("Unsupported URL", ignoreCase = true) ->
                    "За цим посиланням не знайдено підтримуваного відео чи аудіо. Перевірте адресу або змініть посилання."
                raw.contains("Sign in", ignoreCase = true) || Regex("""(?i)\bage\b""").containsMatchIn(raw) ->
                    "Відео вимагає авторизації або має вікові обмеження. YT2TXT не обходить обмеження доступу."
                raw.contains("DRM", ignoreCase = true) ->
                    "Контент захищено DRM і не може бути завантажений."
                raw.contains("Private video", ignoreCase = true) || raw.contains("Video unavailable", ignoreCase = true) ->
                    "Відео недоступне або приватне. Перевірте чи виправте посилання."
                raw.contains("geo", ignoreCase = true) || raw.contains("country", ignoreCase = true) ->
                    "Відео недоступне у вашому регіоні."
                else ->
                    "Не вдалося завантажити через yt-dlp: ${raw.take(220).ifBlank { e.javaClass.simpleName }}. " +
                        "Перевірте посилання або оновіть yt-dlp у Налаштуваннях."
            }
            throw YtDlpException(friendly, e)
        }
    }

    private fun cleanupPartialFiles(dir: File, prefix: String) {
        dir.listFiles()?.forEach { file ->
            if (file.name.startsWith(prefix)) {
                file.delete()
            }
        }
    }
}
