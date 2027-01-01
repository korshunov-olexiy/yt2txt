package com.yt2txt.app.network

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseName: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkAssetName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256AssetUrl: String?
)

sealed class AppUpdateCheckResult {
    data class UpToDate(
        val currentVersion: String,
        val latestVersion: String
    ) : AppUpdateCheckResult()

    data class UpdateAvailable(
        val release: AppReleaseInfo
    ) : AppUpdateCheckResult()
}

class AppUpdateException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Checks and downloads signed APK releases directly from GitHub Releases.
 * - Verifies HTTPS origin (GitHub / GitHub CDN) unless running loopback tests.
 * - Streams APK download with live progress and coroutine cancellation.
 * - Verifies APK ZIP header and SHA-256 checksum against the release .sha256 asset when present.
 */
class AppUpdateManager(
    private val owner: String = DEFAULT_OWNER,
    private val repo: String = DEFAULT_REPO,
    private val apiBaseUrl: String = "https://api.github.com",
    private val allowLoopbackForTests: Boolean = false,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
) {
    companion object {
        const val DEFAULT_OWNER = "korshunov-olexiy"
        const val DEFAULT_REPO = "yt2txt"
        const val MAX_APK_BYTES = 250L * 1024L * 1024L // 250 MB

        private val SHA256_REGEX = Regex("""\b([0-9a-fA-F]{64})\b""")

        fun normalizeVersion(raw: String): String =
            raw.trim().removePrefix("v").removePrefix("V")

        /**
         * Compares dot-separated numeric version strings (e.g., "v1.0.23" vs "1.0.9").
         * Returns >0 if [candidate] is newer than [current], 0 if equal, <0 if older.
         */
        fun compareVersions(candidate: String, current: String): Int {
            val a = parseVersionParts(candidate)
            val b = parseVersionParts(current)
            val maxLen = maxOf(a.size, b.size)
            for (i in 0 until maxLen) {
                val ai = a.getOrElse(i) { 0 }
                val bi = b.getOrElse(i) { 0 }
                if (ai != bi) return ai.compareTo(bi)
            }
            return 0
        }

        private fun parseVersionParts(raw: String): List<Int> {
            val core = normalizeVersion(raw).substringBefore('-').substringBefore('+')
            if (core.isBlank()) return listOf(0)
            return core.split('.').map { seg ->
                seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            }
        }
    }

    suspend fun checkForUpdate(currentVersionName: String): AppUpdateCheckResult = withContext(Dispatchers.IO) {
        val endpoint = "${apiBaseUrl.trimEnd('/')}/repos/$owner/$repo/releases/latest"
        val request = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "YT2TXT-Android/${normalizeVersion(currentVersionName)}")
            .get()
            .build()

        val call = client.newCall(request)
        try {
            call.execute().use { response ->
                if (response.code == 404) {
                    throw AppUpdateException("У репозиторії GitHub поки немає опублікованих релізів.")
                }
                if (response.code == 403 || response.code == 429) {
                    throw AppUpdateException("Перевищено ліміт запитів GitHub API. Спробуйте пізніше.")
                }
                if (!response.isSuccessful) {
                    throw AppUpdateException("Помилка GitHub API (HTTP ${response.code}).")
                }

                val rawJson = response.body?.string().orEmpty()
                if (rawJson.isBlank()) {
                    throw AppUpdateException("Порожня відповідь від GitHub API.")
                }

                val json = JSONObject(rawJson)
                val tagName = json.optString("tag_name").trim()
                if (tagName.isBlank()) {
                    throw AppUpdateException("Реліз на GitHub не містить тегу версії.")
                }
                val latestVersion = normalizeVersion(tagName)
                val currentNormalized = normalizeVersion(currentVersionName)

                if (compareVersions(latestVersion, currentNormalized) <= 0) {
                    return@withContext AppUpdateCheckResult.UpToDate(
                        currentVersion = currentNormalized,
                        latestVersion = latestVersion
                    )
                }

                val assets = json.optJSONArray("assets")
                    ?: throw AppUpdateException("У релізі $tagName немає файлів для завантаження.")

                var bestApk: JSONObject? = null
                var bestScore = -1
                val shaAssets = mutableMapOf<String, String>()

                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name").trim()
                    val dlUrl = asset.optString("browser_download_url").trim()
                    if (name.isBlank() || dlUrl.isBlank()) continue

                    if (name.endsWith(".sha256", ignoreCase = true)) {
                        shaAssets[name.lowercase()] = dlUrl
                    } else if (name.endsWith(".apk", ignoreCase = true)) {
                        val lower = name.lowercase()
                        val score = when {
                            lower.contains("arm64-v8a") && lower.contains("release") -> 100
                            lower.contains("arm64") && !lower.contains("debug") -> 80
                            lower.contains("release") -> 60
                            !lower.contains("debug") -> 40
                            else -> 10
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestApk = asset
                        }
                    }
                }

                val chosen = bestApk
                    ?: throw AppUpdateException("У релізі $tagName не знайдено APK-файлу для встановлення.")

                val apkName = chosen.optString("name").trim()
                val apkUrl = chosen.optString("browser_download_url").trim()
                validateAssetUrl(apkUrl)

                val shaUrl = shaAssets["${apkName.lowercase()}.sha256"]
                    ?.also { validateAssetUrl(it) }

                val release = AppReleaseInfo(
                    tagName = tagName,
                    versionName = latestVersion,
                    releaseName = json.optString("name").trim().ifBlank { tagName },
                    releaseNotes = json.optString("body").trim(),
                    htmlUrl = json.optString("html_url").trim(),
                    apkAssetName = apkName,
                    apkDownloadUrl = apkUrl,
                    apkSizeBytes = chosen.optLong("size", -1L),
                    sha256AssetUrl = shaUrl
                )
                AppUpdateCheckResult.UpdateAvailable(release)
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (e: AppUpdateException) {
            throw e
        } catch (e: Exception) {
            throw AppUpdateException("Не вдалося перевірити оновлення: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    suspend fun downloadAndVerifyApk(
        release: AppReleaseInfo,
        updatesDir: File,
        onProgress: (Float?) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        validateAssetUrl(release.apkDownloadUrl)
        updatesDir.mkdirs()
        cleanupOldUpdates(updatesDir)

        val expectedSha256 = release.sha256AssetUrl?.let { fetchExpectedSha256(it) }

        val safeFileName = release.apkAssetName
            .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
        val finalFile = File(updatesDir, safeFileName)
        val partFile = File(updatesDir, "$safeFileName.part")
        partFile.delete()
        finalFile.delete()

        val request = Request.Builder()
            .url(release.apkDownloadUrl)
            .header("User-Agent", "YT2TXT-Android")
            .get()
            .build()

        val call = client.newCall(request)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw AppUpdateException("Не вдалося завантажити APK (HTTP ${response.code}).")
                }
                val body = response.body ?: throw AppUpdateException("Порожня відповідь при завантаженні APK.")
                val totalBytes = body.contentLength().takeIf { it > 0L }
                    ?: release.apkSizeBytes.takeIf { it > 0L }
                    ?: -1L
                if (totalBytes > MAX_APK_BYTES) {
                    throw AppUpdateException("Файл оновлення перевищує допустимий розмір.")
                }

                val digest = MessageDigest.getInstance("SHA-256")
                var readTotal = 0L
                val magic = ByteArray(4)
                var magicRead = 0

                BufferedOutputStream(FileOutputStream(partFile), 64 * 1024).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n <= 0) break

                            if (magicRead < 4) {
                                val copy = minOf(n, 4 - magicRead)
                                System.arraycopy(buf, 0, magic, magicRead, copy)
                                magicRead += copy
                            }

                            readTotal += n
                            if (readTotal > MAX_APK_BYTES) {
                                throw AppUpdateException("Завантаження зупинено: перевищено ліміт розміру APK.")
                            }
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)

                            if (totalBytes > 0L) {
                                onProgress((readTotal.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                            } else {
                                onProgress(null)
                            }
                        }
                    }
                    out.flush()
                }

                if (readTotal <= 0L || magicRead < 4 ||
                    magic[0] != 0x50.toByte() || magic[1] != 0x4B.toByte() ||
                    magic[2] != 0x03.toByte() || magic[3] != 0x04.toByte()
                ) {
                    partFile.delete()
                    throw AppUpdateException("Завантажений файл не є коректним APK-архівом.")
                }

                if (expectedSha256 != null) {
                    val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                        partFile.delete()
                        throw AppUpdateException("Помилка перевірки цілісності SHA-256. Встановлення скасовано.")
                    }
                }

                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                onProgress(1f)
                finalFile
            }
        } catch (ce: CancellationException) {
            call.cancel()
            partFile.delete()
            finalFile.delete()
            throw ce
        } catch (e: AppUpdateException) {
            partFile.delete()
            finalFile.delete()
            throw e
        } catch (e: Exception) {
            partFile.delete()
            finalFile.delete()
            throw AppUpdateException("Помилка завантаження оновлення: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    private suspend fun fetchExpectedSha256(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "YT2TXT-Android")
            .get()
            .build()
        val call = client.newCall(request)
        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) return null
                val text = response.body?.string().orEmpty()
                SHA256_REGEX.find(text)?.groupValues?.getOrNull(1)?.lowercase()
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun validateAssetUrl(url: String) {
        val parsed = url.toHttpUrlOrNull()
            ?: throw AppUpdateException("Некоректне посилання на файл оновлення.")
        if (allowLoopbackForTests) return
        if (!parsed.scheme.equals("https", ignoreCase = true)) {
            throw AppUpdateException("Оновлення дозволено завантажувати лише через HTTPS.")
        }
        val host = parsed.host.lowercase()
        val allowed = host == "github.com" ||
            host.endsWith(".github.com") ||
            host == "githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
        if (!allowed) {
            throw AppUpdateException("Непідтримуване джерело завантаження оновлення: $host")
        }
    }

    private fun cleanupOldUpdates(updatesDir: File) {
        updatesDir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".apk", ignoreCase = true) || f.name.endsWith(".part", ignoreCase = true))) {
                f.delete()
            }
        }
    }

    /**
     * Copies a verified APK into the device's public Downloads folder (used when the user has not
     * granted REQUEST_INSTALL_PACKAGES / unknown-sources install permission).
     * Uses MediaStore.Downloads on Android 10+ (API 29+) with zero extra storage permissions.
     */
    suspend fun saveApkToPublicDownloads(
        context: Context,
        verifiedApk: File,
        displayName: String
    ): String = withContext(Dispatchers.IO) {
        if (!verifiedApk.isFile || verifiedApk.length() <= 0L) {
            throw AppUpdateException("Перевірений APK-файл відсутній для збереження.")
        }
        val safeName = displayName
            .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw AppUpdateException("Не вдалося створити файл у каталозі «Завантаження».")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    verifiedApk.inputStream().use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                    out.flush()
                } ?: throw AppUpdateException("Не вдалося відкрити потік запису у «Завантаження».")

                val done = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
                safeName
            } catch (e: Exception) {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Exception) {
                }
                if (e is AppUpdateException) throw e
                throw AppUpdateException("Не вдалося зберегти APK у «Завантаження»: ${e.message ?: e.javaClass.simpleName}", e)
            }
        } else {
            @Suppress("DEPRECATION")
            val publicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = if (publicDir != null && (publicDir.exists() || publicDir.mkdirs()) && publicDir.canWrite()) {
                publicDir
            } else {
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: throw AppUpdateException("Каталог «Завантаження» недоступний для запису.")
            }
            targetDir.mkdirs()
            val outFile = File(targetDir, safeName)
            try {
                verifiedApk.inputStream().use { input ->
                    FileOutputStream(outFile).use { out ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                        out.flush()
                    }
                }
                safeName
            } catch (e: Exception) {
                outFile.delete()
                throw AppUpdateException("Не вдалося зберегти APK у «Завантаження»: ${e.message ?: e.javaClass.simpleName}", e)
            }
        }
    }
}
