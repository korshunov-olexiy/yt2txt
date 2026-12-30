package com.yt2txt.app.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class ExtractedYouTubeAudio(
    val title: String,
    val audioStreamUrl: String,
    val durationSec: Long?,
    val mimeType: String?,
    val fileExtension: String
)

class YouTubeExtractionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Extracts a single progressive/HTTPS audio stream for an allowed YouTube video
 * using NewPipeExtractor (no playlists, no DRM/auth bypass).
 */
class YouTubeExtractorAdapter(
    private val httpClient: OkHttpClient
) {
    companion object {
        private val initialized = AtomicBoolean(false)
    }

    private fun ensureInitialized() {
        if (initialized.compareAndSet(false, true)) {
            NewPipe.init(OkHttpNewPipeDownloader(httpClient))
        }
    }

    suspend fun extractAudio(url: String): ExtractedYouTubeAudio = withContext(Dispatchers.IO) {
        ensureInitialized()
        try {
            val youtube = ServiceList.YouTube
            val extractor = youtube.getStreamExtractor(url)
            extractor.fetchPage()

            val audioStreams: List<AudioStream> = extractor.audioStreams
                .filter { stream ->
                    stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                        !stream.content.isNullOrBlank() &&
                        stream.content.startsWith("https://", ignoreCase = true)
                }

            val best = audioStreams
                .sortedWith(
                    compareByDescending<AudioStream> {
                        val suffix = it.format?.suffix?.lowercase().orEmpty()
                        suffix == "m4a" || suffix == "webm" || suffix == "opus"
                    }.thenByDescending { it.averageBitrate }
                )
                .firstOrNull()
                ?: throw YouTubeExtractionException(
                    "Для цього YouTube-відео не знайдено доступної відкритої аудіодоріжки. " +
                        "Можливо, відео має обмеження доступу або DRM. Спробуйте відкрити локальний файл."
                )

            val ext = best.format?.suffix?.lowercase()?.takeIf { it.isNotBlank() } ?: "m4a"
            val duration = extractor.length.takeIf { it > 0L }
            val title = extractor.name?.trim()?.takeIf { it.isNotBlank() } ?: "YouTube"

            ExtractedYouTubeAudio(
                title = title,
                audioStreamUrl = best.content,
                durationSec = duration,
                mimeType = best.format?.mimeType,
                fileExtension = ext
            )
        } catch (e: YouTubeExtractionException) {
            throw e
        } catch (e: Exception) {
            val rawMsg = e.message.orEmpty()
            val friendly = when {
                rawMsg.contains("Sign in", ignoreCase = true) || rawMsg.contains("age", ignoreCase = true) ->
                    "Відео вимагає авторизації або має вікові обмеження. YT2TXT не обходить обмеження доступу — скористайтеся локальним файлом."
                rawMsg.contains("private", ignoreCase = true) || rawMsg.contains("unavailable", ignoreCase = true) ->
                    "Відео недоступне або приватне. Перевірте посилання або відкрийте локальний файл."
                rawMsg.contains("geo", ignoreCase = true) || rawMsg.contains("country", ignoreCase = true) ->
                    "Відео обмежене для вашого регіону. Скористайтеся локальним файлом."
                else ->
                    "Не вдалося отримати аудіо з YouTube: ${rawMsg.ifBlank { e.javaClass.simpleName }}. Спробуйте відкрити локальний файл."
            }
            throw YouTubeExtractionException(friendly, e)
        }
    }

    private class OkHttpNewPipeDownloader(
        baseClient: OkHttpClient
    ) : Downloader() {
        private val client = baseClient.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        override fun execute(request: org.schabi.newpipe.extractor.downloader.Request): Response {
            val reqBuilder = Request.Builder()
                .url(request.url())
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                )

            for ((headerName, values) in request.headers()) {
                reqBuilder.removeHeader(headerName)
                for (value in values) {
                    reqBuilder.addHeader(headerName, value)
                }
            }

            val dataToSend = request.dataToSend()
            when (request.httpMethod().uppercase()) {
                "POST" -> reqBuilder.post((dataToSend ?: ByteArray(0)).toRequestBody(null))
                "HEAD" -> reqBuilder.head()
                else -> reqBuilder.get()
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 429) {
                    throw ReCaptchaException("reCaptcha Challenge requested", request.url())
                }
                val body = resp.body?.string()
                val latestUrl = resp.request.url.toString()
                return Response(
                    resp.code,
                    resp.message,
                    resp.headers.toMultimap(),
                    body,
                    latestUrl
                )
            }
        }
    }
}
