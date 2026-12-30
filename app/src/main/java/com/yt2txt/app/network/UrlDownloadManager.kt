package com.yt2txt.app.network

import android.os.StatFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class DownloadedMedia(
    val file: File,
    val title: String,
    val mimeType: String?,
    val durationSec: Long? = null
)

class MediaDownloadException(message: String, cause: Throwable? = null) : Exception(message, cause)

class UrlDownloadManager(
    baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build(),
    private val ytDlpAdapter: MediaExtractorAdapter? = null,
    private val allowLoopbackForTests: Boolean = false
) {
    companion object {
        const val MAX_DOWNLOAD_BYTES = 500L * 1024L * 1024L // 500 MB
        const val MIN_FREE_MARGIN_BYTES = 64L * 1024L * 1024L // 64 MB safety reserve
        const val MAX_REDIRECTS = 5
    }

    // Redirects handled manually so every hop is checked for scheme & private IP safety
    private val noRedirectClient: OkHttpClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun downloadMedia(
        rawUrl: String,
        targetDir: File,
        onStageDetail: (String) -> Unit = {},
        onProgress: (Float?) -> Unit = {}
    ): DownloadedMedia = withContext(Dispatchers.IO) {
        val validation = if (allowLoopbackForTests) {
            val parsed = rawUrl.trim().toHttpUrlOrNull()
                ?: throw MediaDownloadException("Некоректний URL.")
            UrlValidationResult.Valid(parsed.toString(), UrlValidator.isYouTubeUrl(rawUrl))
        } else {
            UrlValidator.validateUrlSyntax(rawUrl)
        }

        val valid = when (validation) {
            is UrlValidationResult.Invalid -> throw MediaDownloadException(validation.reason)
            is UrlValidationResult.Valid -> validation
        }

        if (valid.isYouTube) {
            val adapter = ytDlpAdapter
                ?: throw MediaDownloadException("Адаптер yt-dlp недоступний. Спробуйте відкрити локальний файл.")
            ensureDiskSpace(targetDir, 16L * 1024L * 1024L)
            onStageDetail("Завантаження аудіо через yt-dlp…")
            try {
                return@withContext adapter.downloadAudio(
                    url = valid.normalizedUrl,
                    targetDir = targetDir,
                    onProgress = onProgress
                )
            } catch (e: YtDlpException) {
                throw MediaDownloadException(e.message ?: "Помилка yt-dlp.", e)
            }
        }

        val effectiveUrl = valid.normalizedUrl
        val parsed = effectiveUrl.toHttpUrlOrNull()
        val lastSeg = parsed?.pathSegments?.lastOrNull { it.isNotBlank() }
        val title = lastSeg ?: parsed?.host ?: "Медіа з інтернету"
        val suggestedExt = lastSeg?.substringAfterLast('.', "")
            ?.lowercase()
            ?.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
            ?: "media"

        targetDir.mkdirs()
        val destFile = File(targetDir, "download_${System.currentTimeMillis()}.$suggestedExt")
        downloadWithSafeRedirects(effectiveUrl, destFile, onProgress).let { mime ->
            DownloadedMedia(
                file = destFile,
                title = title,
                mimeType = mime,
                durationSec = null
            )
        }
    }

    private suspend fun downloadWithSafeRedirects(
        startUrl: String,
        destFile: File,
        onProgress: (Float?) -> Unit
    ): String? {
        var currentUrl = startUrl
        var redirects = 0

        while (true) {
            currentCoroutineContext().ensureActive()

            if (!allowLoopbackForTests) {
                val hopCheck = UrlValidator.validateUrlSyntax(currentUrl)
                if (hopCheck is UrlValidationResult.Invalid) {
                    throw MediaDownloadException("Небезпечне перенаправлення: ${hopCheck.reason}")
                }
                val host = currentUrl.toHttpUrlOrNull()?.host.orEmpty()
                UrlValidator.validateResolvedHost(host)?.let { err ->
                    throw MediaDownloadException(err)
                }
            }

            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "YT2TXT/1.0 (Android)")
                .get()
                .build()

            val call = noRedirectClient.newCall(request)
            try {
                call.execute().use { response ->
                    if (response.code in 300..399) {
                        val location = response.header("Location")
                            ?: throw MediaDownloadException("Сервер повернув перенаправлення без адреси.")
                        redirects++
                        if (redirects > MAX_REDIRECTS) {
                            throw MediaDownloadException("Забагато перенаправлень (понад $MAX_REDIRECTS).")
                        }
                        val resolved = response.request.url.resolve(location)
                            ?: throw MediaDownloadException("Некоректна адреса перенаправлення.")
                        currentUrl = resolved.toString()
                        return@use
                    }

                    if (!response.isSuccessful) {
                        throw MediaDownloadException(
                            "Не вдалося завантажити медіа (HTTP ${response.code}). Спробуйте відкрити локальний файл."
                        )
                    }

                    val contentType = response.header("Content-Type")?.lowercase()?.substringBefore(';')?.trim()
                    if (contentType != null && isDisallowedContentType(contentType)) {
                        throw MediaDownloadException(
                            "За посиланням знаходиться вебсторінка ($contentType), а не аудіо чи відео. " +
                                "Вкажіть пряме посилання на медіафайл, посилання YouTube або відкрийте локальний файл."
                        )
                    }

                    val contentLength = response.body?.contentLength() ?: -1L
                    if (contentLength > MAX_DOWNLOAD_BYTES) {
                        throw MediaDownloadException("Файл перевищує обмеження розміру (500 МБ).")
                    }
                    ensureDiskSpace(destFile.parentFile!!, if (contentLength > 0L) contentLength else 10L * 1024L * 1024L)

                    val body = response.body ?: throw MediaDownloadException("Порожня відповідь сервера.")
                    var totalRead = 0L
                    val sniffBuf = ByteArray(512)
                    var sniffLen = 0

                    BufferedOutputStream(FileOutputStream(destFile), 64 * 1024).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n <= 0) break

                                if (sniffLen < sniffBuf.size) {
                                    val copy = minOf(n, sniffBuf.size - sniffLen)
                                    System.arraycopy(buf, 0, sniffBuf, sniffLen, copy)
                                    sniffLen += copy
                                    if (sniffLen >= 32 && looksLikeHtml(sniffBuf, sniffLen)) {
                                        throw MediaDownloadException(
                                            "Отримано HTML-сторінку замість аудіофайлу. Вкажіть пряме медіапосилання або локальний файл."
                                        )
                                    }
                                }

                                totalRead += n
                                if (totalRead > MAX_DOWNLOAD_BYTES) {
                                    throw MediaDownloadException("Завантаження зупинено: перевищено ліміт 500 МБ.")
                                }
                                out.write(buf, 0, n)

                                if (contentLength > 0L) {
                                    onProgress((totalRead.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f))
                                } else {
                                    onProgress(null)
                                }
                            }
                        }
                        out.flush()
                    }

                    if (totalRead <= 0L) {
                        destFile.delete()
                        throw MediaDownloadException("Завантажений файл порожній.")
                    }
                    if (sniffLen > 0 && looksLikeHtml(sniffBuf, sniffLen)) {
                        destFile.delete()
                        throw MediaDownloadException(
                            "Отримано HTML-сторінку замість аудіофайлу. Спробуйте локальний файл."
                        )
                    }
                    return contentType
                }
            } catch (ce: CancellationException) {
                call.cancel()
                destFile.delete()
                throw ce
            } catch (e: MediaDownloadException) {
                destFile.delete()
                throw e
            } catch (e: Exception) {
                destFile.delete()
                throw MediaDownloadException(
                    "Помилка завантаження: ${e.message ?: e.javaClass.simpleName}. Спробуйте відкрити локальний файл.",
                    e
                )
            }
        }
    }

    private fun isDisallowedContentType(mime: String): Boolean {
        return mime.startsWith("text/html") ||
            mime.startsWith("application/xhtml") ||
            mime.startsWith("text/plain") ||
            mime.startsWith("application/json") ||
            mime.startsWith("image/")
    }

    private fun looksLikeHtml(bytes: ByteArray, len: Int): Boolean {
        val sample = String(bytes, 0, len, Charsets.UTF_8).trimStart().lowercase()
        return sample.startsWith("<!doctype html") ||
            sample.startsWith("<html") ||
            sample.startsWith("<head") ||
            sample.startsWith("<body") ||
            sample.startsWith("<?xml")
    }

    private fun ensureDiskSpace(dir: File, neededBytes: Long) {
        dir.mkdirs()
        val available = try {
            val statBytes = StatFs(dir.absolutePath).availableBytes
            if (statBytes > 0L) statBytes else dir.usableSpace
        } catch (_: Throwable) {
            dir.usableSpace
        }
        if (available > 0L && available < neededBytes + MIN_FREE_MARGIN_BYTES) {
            throw MediaDownloadException("Недостатньо вільного місця на пристрої для завантаження файлу.")
        }
    }
}
