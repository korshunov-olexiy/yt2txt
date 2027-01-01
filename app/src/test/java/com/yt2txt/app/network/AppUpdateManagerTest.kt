package com.yt2txt.app.network

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class AppUpdateManagerTest {

    @Test
    fun compareVersions_handlesSemVerAndLeadingV() {
        assertTrue(AppUpdateManager.compareVersions("v1.0.23", "1.0.22") > 0)
        assertTrue(AppUpdateManager.compareVersions("1.0.10", "1.0.9") > 0)
        assertTrue(AppUpdateManager.compareVersions("2.0.0", "1.99.99") > 0)
        assertEquals(0, AppUpdateManager.compareVersions("v1.0.22", "1.0.22"))
        assertTrue(AppUpdateManager.compareVersions("1.0.21", "1.0.22") < 0)
    }

    @Test
    fun checkForUpdate_andDownloadWithSha256Verification() = runTest {
        val server = MockWebServer()
        server.start()
        val tmpDir = File.createTempFile("updtest", "").apply { delete(); mkdirs() }
        try {
            val fakeApkBytes = ByteArray(1024) { idx ->
                when (idx) {
                    0 -> 0x50
                    1 -> 0x4B
                    2 -> 0x03
                    3 -> 0x04
                    else -> (idx % 127).toByte()
                }
            }
            val expectedSha = MessageDigest.getInstance("SHA-256")
                .digest(fakeApkBytes)
                .joinToString("") { "%02x".format(it) }

            val apkUrl = server.url("/download/yt2txt-1.0.25-arm64-v8a-release.apk").toString()
            val shaUrl = server.url("/download/yt2txt-1.0.25-arm64-v8a-release.apk.sha256").toString()

            val releaseJson = """
                {
                  "tag_name": "v1.0.25",
                  "name": "YT2TXT v1.0.25",
                  "body": "Оновлення інтерфейсу та виправлення.",
                  "html_url": "https://github.com/korshunov-olexiy/yt2txt/releases/tag/v1.0.25",
                  "assets": [
                    {
                      "name": "yt2txt-1.0.25-arm64-v8a-release.apk",
                      "size": ${fakeApkBytes.size},
                      "browser_download_url": "$apkUrl"
                    },
                    {
                      "name": "yt2txt-1.0.25-arm64-v8a-release.apk.sha256",
                      "size": 96,
                      "browser_download_url": "$shaUrl"
                    }
                  ]
                }
            """.trimIndent()

            val manager = AppUpdateManager(
                apiBaseUrl = server.url("/").toString(),
                allowLoopbackForTests = true
            )

            // 1. Newer release detected
            server.enqueue(MockResponse().setResponseCode(200).setBody(releaseJson))
            val checkNew = manager.checkForUpdate("1.0.22")
            assertTrue(checkNew is AppUpdateCheckResult.UpdateAvailable)
            val release = (checkNew as AppUpdateCheckResult.UpdateAvailable).release
            assertEquals("v1.0.25", release.tagName)
            assertEquals(apkUrl, release.apkDownloadUrl)
            assertEquals(shaUrl, release.sha256AssetUrl)

            // 2. Download & verify matching SHA-256
            server.enqueue(MockResponse().setResponseCode(200).setBody("$expectedSha  yt2txt-1.0.25-arm64-v8a-release.apk\n"))
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(fakeApkBytes)))
            var lastProgress: Float? = null
            val downloaded = manager.downloadAndVerifyApk(release, tmpDir) { lastProgress = it }
            assertTrue(downloaded.isFile)
            assertEquals(fakeApkBytes.size.toLong(), downloaded.length())
            assertEquals(1.0f, lastProgress)

            // 3. Reject corrupted SHA-256
            val wrongSha = "0".repeat(64)
            server.enqueue(MockResponse().setResponseCode(200).setBody("$wrongSha  yt2txt-1.0.25-arm64-v8a-release.apk\n"))
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(fakeApkBytes)))
            try {
                manager.downloadAndVerifyApk(release, tmpDir)
                fail("Expected SHA-256 mismatch to throw AppUpdateException")
            } catch (e: AppUpdateException) {
                assertTrue(e.message!!.contains("SHA-256"))
            }

            // 4. Up-to-date check
            server.enqueue(MockResponse().setResponseCode(200).setBody(releaseJson))
            val checkSame = manager.checkForUpdate("1.0.25")
            assertTrue(checkSame is AppUpdateCheckResult.UpToDate)
        } finally {
            tmpDir.deleteRecursively()
            server.shutdown()
        }
    }
}
