package com.yt2txt.app.network

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class UrlValidatorAndDownloadTest {

    @Test
    fun urlValidator_acceptsHttpsAndYoutube_rejectsUnsafeAndPrivate() {
        val yt = UrlValidator.validateUrlSyntax("https://youtu.be/dQw4w9WgXcQ")
        assertTrue(yt is UrlValidationResult.Valid && yt.isYouTube)

        val direct = UrlValidator.validateUrlSyntax("https://example.com/audio/talk.mp3")
        assertTrue(direct is UrlValidationResult.Valid && !direct.isYouTube)

        assertTrue(UrlValidator.validateUrlSyntax("http://example.com/a.mp3") is UrlValidationResult.Invalid)
        assertTrue(UrlValidator.validateUrlSyntax("file:///etc/passwd") is UrlValidationResult.Invalid)
        assertTrue(UrlValidator.validateUrlSyntax("https://127.0.0.1/audio.mp3") is UrlValidationResult.Invalid)
        assertTrue(UrlValidator.validateUrlSyntax("https://192.168.0.1/a.mp3") is UrlValidationResult.Invalid)
        assertTrue(UrlValidator.validateUrlSyntax("https://localhost/a.mp3") is UrlValidationResult.Invalid)

        val extracted = UrlValidator.extractFirstUrl("Подивись це відео: https://youtu.be/abc123XYZ! Дуже цікаво")
        assertEquals("https://youtu.be/abc123XYZ", extracted)
    }

    @Test
    fun downloadManager_rejectsHtmlPageByContentTypeAndSniffing() = runTest {
        val server = MockWebServer()
        server.start()
        val tmpDir = File.createTempFile("dltest", "").apply { delete(); mkdirs() }
        try {
            val manager = UrlDownloadManager(allowLoopbackForTests = true)

            // 1. HTML Content-Type rejected
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody("<html><body>Not audio</body></html>")
            )
            try {
                manager.downloadMedia(server.url("/page").toString(), tmpDir)
                fail("Expected MediaDownloadException for text/html")
            } catch (e: MediaDownloadException) {
                assertTrue(e.message!!.contains("вебсторінка") || e.message!!.contains("HTML"))
            }

            // 2. HTML disguised as application/octet-stream caught by magic sniffing
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/octet-stream")
                    .setBody("   <!DOCTYPE html><html><head><title>Login</title></head></html>")
            )
            try {
                manager.downloadMedia(server.url("/disguised.mp3").toString(), tmpDir)
                fail("Expected MediaDownloadException for HTML body")
            } catch (e: MediaDownloadException) {
                assertTrue(e.message!!.contains("HTML"))
            }

            // 3. Valid binary audio payload succeeds
            val fakeWav = ByteArray(1024) { idx -> if (idx < 4) "RIFF"[idx].code.toByte() else 0x11 }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "audio/wav")
                    .setBody(okio.Buffer().write(fakeWav))
            )
            val result = manager.downloadMedia(server.url("/sample.wav").toString(), tmpDir)
            assertTrue(result.file.isFile)
            assertEquals(1024L, result.file.length())
        } finally {
            tmpDir.deleteRecursively()
            server.shutdown()
        }
    }

    @Test
    fun downloadManager_routesYouTubeUrlsToYtDlpAdapter() = runTest {
        val tmpDir = File.createTempFile("ytdlp_test", "").apply { delete(); mkdirs() }
        try {
            val fakeAudio = File(tmpDir, "video.m4a").apply { writeBytes(ByteArray(256) { 0x22 }) }
            var calledUrl: String? = null
            val fakeAdapter = object : MediaExtractorAdapter {
                override suspend fun ensureInitialized() {}
                override suspend fun getVersion(): String = "2026.12.01"
                override suspend fun update(channel: YtDlpUpdateChannel): YtDlpUpdateResult =
                    YtDlpUpdateResult(false, "2026.12.01", "OK")

                override suspend fun downloadAudio(
                    url: String,
                    targetDir: File,
                    onProgress: (Float?) -> Unit,
                    preferVideo: Boolean
                ): DownloadedMedia {
                    calledUrl = url
                    onProgress(0.5f)
                    onProgress(1.0f)
                    return DownloadedMedia(fakeAudio, "Sample YT Title", "audio/mp4", 125L)
                }
            }

            val manager = UrlDownloadManager(ytDlpAdapter = fakeAdapter)
            var lastProgress: Float? = null
            val downloaded = manager.downloadMedia(
                rawUrl = "https://youtu.be/dQw4w9WgXcQ",
                targetDir = tmpDir,
                onProgress = { lastProgress = it }
            )

            assertEquals("https://youtu.be/dQw4w9WgXcQ", calledUrl)
            assertEquals("Sample YT Title", downloaded.title)
            assertEquals(125L, downloaded.durationSec)
            assertEquals(1.0f, lastProgress)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun downloadManager_routesTikTokAndHtmlWebPagesToYtDlpAdapter() = runTest {
        val server = MockWebServer()
        server.start()
        val tmpDir = File.createTempFile("ytdlp_web_test", "").apply { delete(); mkdirs() }
        try {
            val fakeAudio = File(tmpDir, "clip.mp4").apply { writeBytes(ByteArray(256) { 0x33 }) }
            val calledUrls = mutableListOf<String>()
            val preferVideoCalls = mutableListOf<Boolean>()
            val fakeAdapter = object : MediaExtractorAdapter {
                override suspend fun ensureInitialized() {}
                override suspend fun getVersion(): String = "2026.12.01"
                override suspend fun update(channel: YtDlpUpdateChannel): YtDlpUpdateResult =
                    YtDlpUpdateResult(false, "2026.12.01", "OK")

                override suspend fun downloadAudio(
                    url: String,
                    targetDir: File,
                    onProgress: (Float?) -> Unit,
                    preferVideo: Boolean
                ): DownloadedMedia {
                    calledUrls.add(url)
                    preferVideoCalls.add(preferVideo)
                    return DownloadedMedia(fakeAudio, "Extracted Web Video", "video/mp4", 42L)
                }
            }

            // 1. Known platform like TikTok short link goes straight to yt-dlp (audio default)
            assertTrue(UrlValidator.isKnownExtractorUrl("https://vt.tiktok.com/YSJYk1RW9L/"))
            val manager = UrlDownloadManager(ytDlpAdapter = fakeAdapter, allowLoopbackForTests = true)
            val tiktokRes = manager.downloadMedia("https://vt.tiktok.com/YSJYk1RW9L/", tmpDir)
            assertEquals("Extracted Web Video", tiktokRes.title)
            assertEquals("https://vt.tiktok.com/YSJYk1RW9L/", calledUrls.last())
            assertEquals(false, preferVideoCalls.last())

            // 2. Arbitrary web page returning text/html automatically falls back to yt-dlp with preferVideo=true
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody("<!doctype html><html><body><video src='x'></video></body></html>")
            )
            val pageUrl = server.url("/watch/123").toString()
            val webRes = manager.downloadMedia(pageUrl, tmpDir, preferVideo = true)
            assertEquals("Extracted Web Video", webRes.title)
            assertEquals(pageUrl, calledUrls.last())
            assertEquals(true, preferVideoCalls.last())
        } finally {
            tmpDir.deleteRecursively()
            server.shutdown()
        }
    }

    @Test
    fun parseBatchUrls_parsesMultipleLinesDeduplicatesAndReportsInvalidLines() {
        val raw = """
            https://youtu.be/video1
            Дивись: https://www.youtube.com/watch?v=video2
            https://youtu.be/video1
            https://example.com/podcast.mp3
        """.trimIndent()

        val parsed = UrlValidator.parseBatchUrls(raw)
        assertTrue(parsed.errors.isEmpty())
        assertEquals(3, parsed.validUrls.size)
        assertTrue(parsed.validUrls[0].isYouTube)
        assertTrue(parsed.validUrls[1].isYouTube)
        assertTrue(!parsed.validUrls[2].isYouTube)

        val withBad = """
            https://youtu.be/ok1
            http://insecure.example.com/a.mp3
            https://127.0.0.1/private.mp3
        """.trimIndent()
        val parsedBad = UrlValidator.parseBatchUrls(withBad)
        assertEquals(1, parsedBad.validUrls.size)
        assertEquals(2, parsedBad.errors.size)
        assertTrue(parsedBad.errors[0].contains("Рядок 2"))
        assertTrue(parsedBad.errors[1].contains("Рядок 3"))
    }

    @Test
    fun ipv6PrefixesAreNotHostNamePrefixes() {
        val link = "https://[2606:4700:4700::1111]/media"
        assertEquals(listOf(link), UrlValidator.extractAllUrls("Подивіться відео ($link)."))
        assertEquals("https://[::1]", UrlValidator.extractFirstUrl("Приклад https://[::1]"))
        for (host in listOf("fc.example", "fd.example", "fe80.example", "[2606:4700:4700::1111]")) {
            assertTrue(UrlValidator.validateUrlSyntax("https://$host/media") is UrlValidationResult.Valid)
        }
        for (host in listOf("[fc00::1]", "[fd12::1]", "[fe90::1]", "[::1]")) {
            assertTrue(UrlValidator.validateUrlSyntax("https://$host/media") is UrlValidationResult.Invalid)
        }
    }

    @Test
    fun cancellationInterruptsABlockedReadAndRemovesPartialFile() = runBlocking {
        MockWebServer().use { server ->
            val temp = kotlin.io.path.createTempDirectory().toFile()
            try {
                val started = CompletableDeferred<Unit>()
                server.enqueue(MockResponse().setHeader("Content-Type", "audio/wav")
                    .setBody("a".repeat(65536)).throttleBody(1024, 3, java.util.concurrent.TimeUnit.SECONDS))
                val job = launch {
                    UrlDownloadManager(allowLoopbackForTests = true).downloadMedia(
                        server.url("/audio").toString(), temp, onProgress = { started.complete(Unit) }
                    )
                }
                withTimeout(5000) { started.await() }
                withTimeout(1500) { job.cancelAndJoin() }
                assertTrue(temp.listFiles().orEmpty().isEmpty())
            } finally {
                temp.deleteRecursively()
            }
        }
    }
}
