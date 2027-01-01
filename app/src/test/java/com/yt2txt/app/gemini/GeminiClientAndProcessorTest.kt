package com.yt2txt.app.gemini

import com.yt2txt.app.asr.TranscriptCue
import com.yt2txt.app.data.db.GeminiSegmentOutputEntity
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate

class GeminiClientAndProcessorTest {

    private val testCatalogJson = """
        {
          "schemaVersion": 1,
          "verifiedAt": "2026-12-30",
          "validUntil": "2027-03-30",
          "sourceUrl": "https://ai.google.dev/gemini-api/docs/pricing",
          "allowedFreeTierTextModels": [
            {"modelId": "gemini-3.8-flash", "freeInput": true, "freeOutput": true, "supportsStructuredJson": true},
            {"modelId": "gemini-3.5-flash-lite", "freeInput": true, "freeOutput": true, "supportsStructuredJson": true}
          ]
        }
    """.trimIndent()

    private class InMemoryGeminiStore : GeminiProgressStore {
        val saved = mutableMapOf<Int, String>()
        var saveCalls = 0

        override suspend fun loadSavedSegments(
            documentId: String,
            textVersion: Int,
            operation: String,
            targetLang: String,
            modelName: String,
            promptVersion: Int
        ): Map<Int, String> = saved.toMap()

        override suspend fun saveBatchAtomically(outputs: List<GeminiSegmentOutputEntity>) {
            saveCalls++
            for (o in outputs) {
                saved[o.segmentId] = o.outputText
            }
        }
    }

    @Test
    fun listModels_paginatesDeduplicatesFiltersPaidAndNonText_andSendsKeyOnlyInHeader() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // Page 1: contains valid Free Tier model, duplicate, paid model, embedding model, and nextPageToken
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "models": [
                        {
                          "name": "models/gemini-3.8-flash",
                          "displayName": "Gemini 3.8 Flash",
                          "inputTokenLimit": 1000000,
                          "outputTokenLimit": 65536,
                          "supportedGenerationMethods": ["generateContent", "countTokens"]
                        },
                        {
                          "name": "models/gemini-4-carbon",
                          "displayName": "Gemini 4 Carbon (Paid Only)",
                          "inputTokenLimit": 1000000,
                          "outputTokenLimit": 65536,
                          "supportedGenerationMethods": ["generateContent"]
                        },
                        {
                          "name": "models/gemini-embedding-001",
                          "displayName": "Gemini Embedding",
                          "inputTokenLimit": 2048,
                          "outputTokenLimit": 0,
                          "supportedGenerationMethods": ["embedContent"]
                        }
                      ],
                      "nextPageToken": "page_2"
                    }
                    """.trimIndent()
                )
            )
            // Page 2: duplicate gemini-3.8-flash + valid gemini-3.5-flash-lite + TTS model + repeating token loop guard
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "models": [
                        {
                          "name": "models/gemini-3.8-flash",
                          "displayName": "Gemini 3.8 Flash Duplicate",
                          "inputTokenLimit": 1000000,
                          "outputTokenLimit": 65536,
                          "supportedGenerationMethods": ["generateContent"]
                        },
                        {
                          "name": "models/gemini-3.5-flash-lite",
                          "displayName": "Gemini 3.5 Flash-Lite",
                          "inputTokenLimit": 1000000,
                          "outputTokenLimit": 65536,
                          "supportedGenerationMethods": ["generateContent"]
                        },
                        {
                          "name": "models/gemini-3.8-flash-tts",
                          "displayName": "Gemini TTS",
                          "inputTokenLimit": 8000,
                          "outputTokenLimit": 8000,
                          "supportedGenerationMethods": ["generateContent"]
                        }
                      ],
                      "nextPageToken": "page_2"
                    }
                    """.trimIndent()
                )
            )

            val client = GeminiApiClient(baseUrl = server.url("").toString().trimEnd('/'))
            val all = client.listAllModels("SECRET_TEST_KEY")

            // Exactly 2 requests (stopped on repeated nextPageToken)
            assertEquals(2, server.requestCount)
            val req1 = server.takeRequest()
            val req2 = server.takeRequest()
            assertEquals("SECRET_TEST_KEY", req1.getHeader("x-goog-api-key"))
            assertNull(req1.requestUrl?.queryParameter("key"))
            assertEquals("page_2", req2.requestUrl?.queryParameter("pageToken"))

            // Deduplicated raw count: 5 unique models
            assertEquals(5, all.size)

            val catalog = GeminiFreeTierCatalog.parse(testCatalogJson) { LocalDate.of(2026, 12, 30) }
            val result = catalog.filterLiveModels(all) as CatalogValidationResult.Valid
            assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.8-flash"), result.eligibleModels.map { it.modelId })
            assertEquals(2, result.excludedNonTextCount) // embedding + tts
            assertEquals(1, result.excludedPaidOrUnknownCount) // gemini-4-carbon
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun staleCatalog_blocksAllModelsAndGeneration() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val staleCatalog = GeminiFreeTierCatalog.parse(testCatalogJson) { LocalDate.of(2027, 4, 15) }
            assertTrue(staleCatalog.isStale())
            assertFalse(staleCatalog.isAllowedFreeTierModel("models/gemini-3.8-flash"))

            val client = GeminiApiClient(baseUrl = server.url("").toString().trimEnd('/'))
            val processor = GeminiProcessor(client, staleCatalog, InMemoryGeminiStore())
            val res = processor.run(
                apiKey = "KEY",
                request = GeminiRunRequest(
                    documentId = "d1",
                    textVersion = 1,
                    sourceLanguage = "en",
                    operation = GeminiOperation.TRANSLATE_UK,
                    model = GeminiModelInfo("models/gemini-3.8-flash", "gemini-3.8-flash", "Flash", "", 100000, 8192),
                    cues = listOf(TranscriptCue(1, 0, 1000, "Hello")),
                    freeTierConfirmedInSession = true,
                    dataSharingConsentGiven = true
                )
            )
            assertTrue(res is GeminiRunResult.PartialFailure)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun withoutConsent_zeroRequestsAreSent() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val catalog = GeminiFreeTierCatalog.parse(testCatalogJson) { LocalDate.of(2026, 12, 30) }
            val client = GeminiApiClient(baseUrl = server.url("").toString().trimEnd('/'))
            val processor = GeminiProcessor(client, catalog, InMemoryGeminiStore())

            val res = processor.run(
                apiKey = "KEY",
                request = GeminiRunRequest(
                    documentId = "d1",
                    textVersion = 1,
                    sourceLanguage = "en",
                    operation = GeminiOperation.TRANSLATE_UK,
                    model = GeminiModelInfo("models/gemini-3.8-flash", "gemini-3.8-flash", "Flash", "", 100000, 8192),
                    cues = listOf(TranscriptCue(1, 0, 1000, "Secret text")),
                    freeTierConfirmedInSession = true,
                    dataSharingConsentGiven = false
                )
            )
            assertTrue(res is GeminiRunResult.PartialFailure)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun errorCodes_403_404_429_503_andRedirects_areClassifiedProperly() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val client = GeminiApiClient(baseUrl = server.url("").toString().trimEnd('/'))

            // 403 Forbidden
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"message":"Forbidden"}}"""))
            try {
                client.listAllModels("KEY")
                fail("Expected AccessDenied")
            } catch (_: GeminiApiError.AccessDenied) {
            }

            // 404 Deleted model
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"Not Found"}}"""))
            try {
                client.generateContent("KEY", "models/gemini-removed", "sys", "hi")
                fail("Expected ModelNotFound")
            } catch (_: GeminiApiError.ModelNotFound) {
            }

            // 429 Daily quota vs temporary RPM
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Quota exceeded for quota metric GenerateRequestsPerDay"}}"""))
            try {
                client.generateContent("KEY", "models/gemini-3.8-flash", "sys", "hi")
                fail("Expected DailyQuotaExhausted")
            } catch (_: GeminiApiError.DailyQuotaExhausted) {
            }

            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "7").setBody("""{"error":{"message":"Too many requests"}}"""))
            try {
                client.generateContent("KEY", "models/gemini-3.8-flash", "sys", "hi")
                fail("Expected RateLimited")
            } catch (e: GeminiApiError.RateLimited) {
                assertEquals(7L, e.retryAfterSeconds)
            }

            // 503 Server Error
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Unavailable"}}"""))
            try {
                client.generateContent("KEY", "models/gemini-3.8-flash", "sys", "hi")
                fail("Expected ServerError")
            } catch (e: GeminiApiError.ServerError) {
                assertEquals(503, e.code)
            }

            // 302 Redirect blocked so key never leaks
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://evil.example.com/steal"))
            try {
                client.listAllModels("KEY")
                fail("Expected UnexpectedRedirect")
            } catch (_: GeminiApiError.UnexpectedRedirect) {
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun recoveryScenario_block5MissingIdAndTruncatedJson_resumesWithoutReprocessing1To4() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val catalog = GeminiFreeTierCatalog.parse(testCatalogJson) { LocalDate.of(2026, 12, 30) }
            val client = GeminiApiClient(baseUrl = server.url("").toString().trimEnd('/'))
            val store = InMemoryGeminiStore()
            // 2 segments per batch -> 10 segments = 5 batches (batch 5 holds IDs 9 and 10)
            val cues = (1..10).map { i -> TranscriptCue(i, i * 1000L, i * 1000L + 900L, "Line $i") }
            val model = GeminiModelInfo("models/gemini-3.8-flash", "gemini-3.8-flash", "Flash", "", 100000, 8192)
            val processor = GeminiProcessor(
                apiClient = client,
                catalog = catalog,
                store = store,
                maxSegmentsPerBatch = 2,
                sleepFn = {}
            )

            // Batches 1..4 succeed cleanly
            for (batchStart in listOf(1, 3, 5, 7)) {
                server.enqueue(
                    geminiJsonResponse(
                        """{"segments":[{"id":$batchStart,"text":"Рядок $batchStart"},{"id":${batchStart + 1},"text":"Рядок ${batchStart + 1}"}]}"""
                    )
                )
            }
            // Batch 5 fails with daily quota exhaustion right after batches 1..4 were persisted!
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Quota exceeded per day"}}"""))

            val run1 = processor.run(
                apiKey = "KEY",
                request = GeminiRunRequest("doc1", 1, "en", GeminiOperation.TRANSLATE_UK, model, cues, true, true)
            )
            assertTrue(run1 is GeminiRunResult.PartialFailure)
            assertEquals(8, (run1 as GeminiRunResult.PartialFailure).completedCount)
            assertEquals(5, server.requestCount)
            assertEquals(8, store.saved.size) // Segments 1..8 atomically persisted

            // Now simulate restart & resume! Batches 1..4 MUST NOT be re-requested.
            // Batch 5 (IDs 9, 10) first returns a missing ID (only ID 9), then on split:
            // left (ID 9) returns truncated JSON once, then succeeds; right (ID 10) succeeds!
            server.enqueue(geminiJsonResponse("""{"segments":[{"id":9,"text":"Рядок 9"}]}""")) // missing ID 10 -> triggers split!
            server.enqueue(geminiJsonResponse("""{"segments":[{"id":9,"text":"Рядок""", finishReason = "MAX_TOKENS")) // truncated JSON -> retries ID 9
            server.enqueue(geminiJsonResponse("""{"segments":[{"id":9,"text":"Рядок 9"}]}""")) // ID 9 succeeds
            server.enqueue(geminiJsonResponse("""{"segments":[{"id":10,"text":"Рядок 10"}]}""")) // ID 10 succeeds

            val run2 = processor.run(
                apiKey = "KEY",
                request = GeminiRunRequest("doc1", 1, "en", GeminiOperation.TRANSLATE_UK, model, cues, true, true)
            )
            assertTrue("Expected CompletedSegments, got $run2", run2 is GeminiRunResult.CompletedSegments)
            val outputs = (run2 as GeminiRunResult.CompletedSegments).outputsBySegmentId
            assertEquals(10, outputs.size)
            for (i in 1..10) {
                assertEquals("Рядок $i", outputs[i])
            }
            // Total requests across both runs: 5 (run1) + 4 (run2 for batch 5 only) = 9 (zero re-requests of batches 1..4!)
            assertEquals(9, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun ukrainianOriginal_skipsRedundantTranslationWithZeroNetworkCalls() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val catalog = GeminiFreeTierCatalog.parse(testCatalogJson) { LocalDate.of(2026, 12, 30) }
            val client = GeminiApiClient(baseUrl = server.url("").toString().trimEnd('/'))
            val processor = GeminiProcessor(client, catalog, InMemoryGeminiStore())
            val cues = listOf(TranscriptCue(1, 0, 1000, "Доброго ранку."))
            val model = GeminiModelInfo("models/gemini-3.8-flash", "gemini-3.8-flash", "Flash", "", 100000, 8192)

            val res = processor.run(
                apiKey = "KEY",
                request = GeminiRunRequest("doc_uk", 1, "uk", GeminiOperation.TRANSLATE_UK, model, cues, true, true)
            )
            assertTrue(res is GeminiRunResult.CompletedSegments && res.skippedRedundantTranslation)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun thinkingModelParts_thoughtTrueIsIgnoredWhenParsingStructuredJson() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val catalog = GeminiFreeTierCatalog.parse(testCatalogJson) { LocalDate.of(2026, 12, 30) }
            val client = GeminiApiClient(baseUrl = server.url("").toString().trimEnd('/'))
            val store = InMemoryGeminiStore()
            val processor = GeminiProcessor(client, catalog, store, sleepFn = {})
            val cues = listOf(TranscriptCue(1, 0, 1000, "Good morning."))
            val model = GeminiModelInfo("models/gemini-3.8-flash", "gemini-3.8-flash", "Flash", "", 100000, 8192)

            val responseWithThoughts = """
                {
                  "candidates": [
                    {
                      "content": {
                        "parts": [
                          {"text": "Translating English greeting to natural Ukrainian...", "thought": true},
                          {"text": "{\"segments\":[{\"id\":1,\"text\":\"Доброго ранку.\"}]}"}
                        ]
                      },
                      "finishReason": "STOP"
                    }
                  ]
                }
            """.trimIndent()
            server.enqueue(MockResponse().setResponseCode(200).setBody(responseWithThoughts))

            val res = processor.run(
                apiKey = "KEY",
                request = GeminiRunRequest("doc_think", 1, "en", GeminiOperation.TRANSLATE_UK, model, cues, true, true)
            )
            assertTrue("Expected CompletedSegments, got $res", res is GeminiRunResult.CompletedSegments)
            assertEquals("Доброго ранку.", (res as GeminiRunResult.CompletedSegments).outputsBySegmentId[1])
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun responseSchemaHttp400_fallsBackGracefullyToSchemaLessJson() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val catalog = GeminiFreeTierCatalog.parse(testCatalogJson) { LocalDate.of(2026, 12, 30) }
            val client = GeminiApiClient(baseUrl = server.url("").toString().trimEnd('/'))
            val store = InMemoryGeminiStore()
            val processor = GeminiProcessor(client, catalog, store, sleepFn = {})
            val cues = listOf(TranscriptCue(1, 0, 1000, "Hello world."))
            val model = GeminiModelInfo("models/gemini-3.8-flash", "gemini-3.8-flash", "Flash", "", 100000, 8192)

            server.enqueue(
                MockResponse().setResponseCode(400)
                    .setBody("""{"error":{"message":"JSON mode is not enabled for this model"}}""")
            )
            server.enqueue(geminiJsonResponse("""{"segments":[{"id":1,"text":"Привіт, світе."}]}"""))

            val res = processor.run(
                apiKey = "KEY",
                request = GeminiRunRequest("doc_fb", 1, "en", GeminiOperation.TRANSLATE_UK, model, cues, true, true)
            )
            assertTrue("Expected CompletedSegments, got $res", res is GeminiRunResult.CompletedSegments)
            assertEquals("Привіт, світе.", (res as GeminiRunResult.CompletedSegments).outputsBySegmentId[1])
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    private fun request(op: GeminiOperation, texts: List<String>) = GeminiRunRequest(
        "doc", 1, "en", op, GeminiModelInfo("models/gemini-3.8-flash", "gemini-3.8-flash", "Flash", "", 200000, 8192),
        texts.mapIndexed { i, text -> TranscriptCue(i + 1, i * 1000L, i * 1000L + 800, text) }, true, true
    )

    private fun testProcessor(server: MockWebServer, store: GeminiProgressStore) = GeminiProcessor(
        GeminiApiClient(baseUrl = server.url("").toString().trimEnd('/')),
        GeminiFreeTierCatalog.parse(testCatalogJson) { LocalDate.of(2026, 12, 30) }, store, sleepFn = {}
    )

    @Test
    fun summaryIncludesTailAndResumesOnlyIncompletePart() = runTest {
        MockWebServer().use { server ->
            val store = InMemoryGeminiStore()
            val proc = testProcessor(server, store)
            val input = request(GeminiOperation.SUMMARY, listOf("x".repeat(120000), "Остання фраза"))
            server.enqueue(geminiJsonResponse("Перша частина"))
            server.enqueue(geminiJsonResponse("Уривок", "MAX_TOKENS"))
            val failed = proc.run("KEY", input) as GeminiRunResult.PartialFailure
            assertEquals(1, failed.completedCount)
            server.takeRequest()
            assertTrue(server.takeRequest().body.readUtf8().contains("Остання фраза"))
            server.enqueue(geminiJsonResponse("Кінець"))
            val result = proc.run("KEY", input) as GeminiRunResult.CompletedSummary
            assertTrue(result.summaryText.contains("Перша частина"))
            assertTrue(result.summaryText.contains("Кінець"))
            assertEquals(3, server.requestCount)
            assertTrue(server.takeRequest().body.readUtf8().contains("Остання фраза"))
        }
    }

    @Test
    fun failedSaveDoesNotAdvanceCompletedCount() = runTest {
        MockWebServer().use { server ->
            val store = object : GeminiProgressStore by InMemoryGeminiStore() {
                override suspend fun saveBatchAtomically(outputs: List<GeminiSegmentOutputEntity>) {
                    error("disk full")
                }
            }
            server.enqueue(geminiJsonResponse("""{"segments":[{"id":1,"text":"Один"}]}"""))
            val result = testProcessor(server, store).run("KEY", request(GeminiOperation.TRANSLATE_UK, listOf("one")))
            assertEquals(0, (result as GeminiRunResult.PartialFailure).completedCount)
        }
    }

    @Test
    fun leftHalfSurvivesRightHalfFailure() = runTest {
        MockWebServer().use { server ->
            val store = InMemoryGeminiStore()
            val proc = testProcessor(server, store)
            val input = request(GeminiOperation.TRANSLATE_UK, listOf("One", "Two"))
            server.enqueue(geminiJsonResponse("{}", "MAX_TOKENS"))
            server.enqueue(geminiJsonResponse("""{"segments":[{"id":1,"text":"Один"}]}"""))
            server.enqueue(MockResponse().setResponseCode(403))
            val partial = proc.run("KEY", input) as GeminiRunResult.PartialFailure
            assertEquals(1, partial.completedCount)
            assertEquals(mapOf(1 to "Один"), store.saved)
            server.enqueue(geminiJsonResponse("""{"segments":[{"id":2,"text":"Два"}]}"""))
            assertTrue(proc.run("KEY", input) is GeminiRunResult.CompletedSegments)
            assertEquals(4, server.requestCount)
        }
    }

    @Test
    fun revocationDuringBackoffPreventsRetry() = runTest {
        MockWebServer().use { server ->
            var permitted = true
            val proc = GeminiProcessor(
                GeminiApiClient(baseUrl = server.url("").toString().trimEnd('/')),
                GeminiFreeTierCatalog.parse(testCatalogJson) { LocalDate.of(2026, 12, 30) },
                InMemoryGeminiStore(), sleepFn = { permitted = false }, maySend = { permitted }
            )
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(geminiJsonResponse("second"))
            val result = runCatching { proc.run("KEY", request(GeminiOperation.SUMMARY, listOf("one"))) }
            assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            assertEquals(1, server.requestCount)
        }
    }

    private fun geminiJsonResponse(innerJson: String, finishReason: String = "STOP"): MockResponse {
        val escaped = innerJson.replace("\\", "\\\\").replace("\"", "\\\"")
        val body = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [{"text": "$escaped"}]
                  },
                  "finishReason": "$finishReason"
                }
              ]
            }
        """.trimIndent()
        return MockResponse().setResponseCode(200).setBody(body)
    }
}
