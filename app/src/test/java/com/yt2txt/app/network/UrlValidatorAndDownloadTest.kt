package com.yt2txt.app.network

import kotlinx.coroutines.test.runTest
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
}
