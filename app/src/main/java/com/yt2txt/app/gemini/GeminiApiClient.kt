package com.yt2txt.app.gemini

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed class GeminiApiError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidApiKey(message: String = "Некоректний API-ключ Gemini. Перевірте ключ у налаштуваннях.") : GeminiApiError(message)
    class AccessDenied(message: String = "Доступ заборонено (HTTP 403). Перевірте обмеження ключа та доступність Gemini API у вашому регіоні.") : GeminiApiError(message)
    class ModelNotFound(val modelName: String, message: String = "Обрана модель ($modelName) недоступна або видалена. Оновіть список і оберіть іншу модель.") : GeminiApiError(message)
    class RateLimited(val retryAfterSeconds: Long?, message: String = "Перевищено частоту запитів (HTTP 429). Спробуйте трохи пізніше.") : GeminiApiError(message)
    class DailyQuotaExhausted(message: String = "Вичерпано денну квоту Free Tier для цього проєкту. Прогрес збережено — продовжити можна після оновлення квоти.") : GeminiApiError(message)
    class ServerError(val code: Int, message: String = "Тимчасова помилка сервера Gemini (HTTP $code).") : GeminiApiError(message)
    class NetworkError(message: String = "Немає з’єднання з сервером Gemini. Перевірте інтернет.", cause: Throwable? = null) : GeminiApiError(message, cause)
    class SafetyBlocked(val finishReason: String, message: String = "Запит заблоковано фільтром безпеки Gemini ($finishReason). Повторні спроби зупинено.") : GeminiApiError(message)
    class UnexpectedRedirect(message: String = "Сервер повернув несподіване перенаправлення. Запит заблоковано з міркувань безпеки.") : GeminiApiError(message)
    class BadResponse(message: String) : GeminiApiError(message)
}

data class GenerateContentOutcome(
    val text: String,
    val finishReason: String
)

@Serializable
private data class ListModelsResponseDto(
    val models: List<ModelItemDto> = emptyList(),
    val nextPageToken: String? = null
)

@Serializable
private data class ModelItemDto(
    val name: String = "",
    val displayName: String? = null,
    val description: String? = null,
    val inputTokenLimit: Int = 0,
    val outputTokenLimit: Int = 0,
    val supportedGenerationMethods: List<String> = emptyList()
)

@Serializable
private data class GenerateContentResponseDto(
    val candidates: List<CandidateDto> = emptyList(),
    val promptFeedback: PromptFeedbackDto? = null
)

@Serializable
private data class PromptFeedbackDto(
    val blockReason: String? = null
)

@Serializable
private data class CandidateDto(
    val content: ContentDto? = null,
    val finishReason: String? = null
)

@Serializable
private data class ContentDto(
    val parts: List<PartDto> = emptyList()
)

@Serializable
private data class PartDto(
    val text: String? = null,
    val thought: Boolean = false
)

/**
 * Dedicated Gemini REST API client:
 * - Sends API key ONLY via `x-goog-api-key` header (never in URL).
 * - Disables all redirects (`followRedirects(false)`, `followSslRedirects(false)`) so keys can never leak to another host.
 * - Handles full pagination with loop detection & deduplication on `/v1beta/models`.
 */
class GeminiApiClient(
    private val baseUrl: String = OFFICIAL_BASE_URL,
    clientBuilder: OkHttpClient.Builder = OkHttpClient.Builder()
) {
    companion object {
        const val OFFICIAL_BASE_URL = "https://generativelanguage.googleapis.com"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MAX_MODEL_PAGES = 50
    }

    private val json = Json { ignoreUnknownKeys = true }

    private val httpClient: OkHttpClient = clientBuilder
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun listAllModels(apiKey: String): List<GeminiModelInfo> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) throw GeminiApiError.InvalidApiKey()

        val seenPageTokens = mutableSetOf<String>()
        val dedupByName = LinkedHashMap<String, GeminiModelInfo>()
        var pageToken: String? = null
        var pages = 0

        while (pages < MAX_MODEL_PAGES) {
            pages++
            val urlBuilder = "$baseUrl/v1beta/models".toHttpUrl().newBuilder()
                .addQueryParameter("pageSize", "100")
            if (!pageToken.isNullOrBlank()) {
                urlBuilder.addQueryParameter("pageToken", pageToken)
            }

            val request = Request.Builder()
                .url(urlBuilder.build())
                .header("x-goog-api-key", cleanKey)
                .header("Accept", "application/json")
                .get()
                .build()

            val bodyText = executeAndValidateHttp(request, modelNameForErrors = null)
            val parsed = try {
                json.decodeFromString<ListModelsResponseDto>(bodyText)
            } catch (e: Exception) {
                throw GeminiApiError.BadResponse("Некоректний JSON каталогу моделей Gemini: ${e.message}")
            }

            for (item in parsed.models) {
                val normName = GeminiFreeTierCatalog.normalizeResourceName(item.name)
                if (normName.isBlank() || normName == "models/") continue
                if (!dedupByName.containsKey(normName)) {
                    dedupByName[normName] = GeminiModelInfo(
                        name = normName,
                        modelId = GeminiFreeTierCatalog.normalizeModelId(normName),
                        displayName = item.displayName?.takeIf { it.isNotBlank() }
                            ?: GeminiFreeTierCatalog.normalizeModelId(normName),
                        description = item.description.orEmpty(),
                        inputTokenLimit = item.inputTokenLimit,
                        outputTokenLimit = item.outputTokenLimit,
                        supportedGenerationMethods = item.supportedGenerationMethods
                    )
                }
            }

            val next = parsed.nextPageToken?.trim()
            if (next.isNullOrEmpty()) break
            if (!seenPageTokens.add(next)) {
                // Guard against repeating page tokens
                break
            }
            pageToken = next
        }

        dedupByName.values.toList()
    }

    suspend fun generateContent(
        apiKey: String,
        modelResourceName: String,
        systemInstruction: String,
        userContent: String,
        responseJsonSchema: JsonObject? = null,
        maxOutputTokens: Int? = null
    ): GenerateContentOutcome = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) throw GeminiApiError.InvalidApiKey()

        // Never double `models/` prefix
        val normalizedResource = GeminiFreeTierCatalog.normalizeResourceName(modelResourceName)
        val endpointUrl = "$baseUrl/v1beta/$normalizedResource:generateContent"

        val payload = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", systemInstruction) })
                })
            })
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", userContent) })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.1)
                if (maxOutputTokens != null && maxOutputTokens > 0) {
                    put("maxOutputTokens", maxOutputTokens)
                }
                if (responseJsonSchema != null) {
                    put("responseMimeType", "application/json")
                    put("responseSchema", responseJsonSchema)
                }
            })
        }.toString()

        val request = Request.Builder()
            .url(endpointUrl)
            .header("x-goog-api-key", cleanKey)
            .header("Accept", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val bodyText = executeAndValidateHttp(request, modelNameForErrors = normalizedResource)
        val parsed = try {
            json.decodeFromString<GenerateContentResponseDto>(bodyText)
        } catch (e: Exception) {
            throw GeminiApiError.BadResponse("Некоректна відповідь generateContent: ${e.message}")
        }

        val blockReason = parsed.promptFeedback?.blockReason
        if (!blockReason.isNullOrBlank() && blockReason != "BLOCK_REASON_UNSPECIFIED") {
            throw GeminiApiError.SafetyBlocked(blockReason)
        }

        val candidate = parsed.candidates.firstOrNull()
            ?: throw GeminiApiError.BadResponse("Gemini повернув порожній список кандидатів.")

        val finishReason = candidate.finishReason ?: "STOP"
        if (finishReason in setOf("SAFETY", "RECITATION", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII")) {
            throw GeminiApiError.SafetyBlocked(finishReason)
        }

        // Exclude internal model thinking parts (thought == true) so structured JSON is never polluted
        val text = candidate.content?.parts
            ?.filter { !it.thought }
            ?.mapNotNull { it.text }
            ?.joinToString(separator = "")
            .orEmpty()

        GenerateContentOutcome(text = text, finishReason = finishReason)
    }

    private suspend fun executeAndValidateHttp(request: Request, modelNameForErrors: String?): String {
        val (response, body) = suspendCancellableCoroutine<Pair<Response, String>> { cont ->
            val call = httpClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(GeminiApiError.NetworkError(cause = e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val body = it.body?.string().orEmpty()
                            if (cont.isActive) cont.resume(it to body)
                        } catch (e: IOException) {
                            if (cont.isActive) cont.resumeWithException(GeminiApiError.NetworkError(cause = e))
                        }
                    }
                }
            })
        }

        response.use { resp ->
            val code = resp.code

            if (code in 300..399) {
                throw GeminiApiError.UnexpectedRedirect()
            }

            if (resp.isSuccessful) {
                return body
            }

            val lowerBody = body.lowercase()
            val detail = extractApiMessage(body)
            val detailSuffix = if (detail.isNotBlank()) " ($detail)" else ""
            when (code) {
                400 -> {
                    if (lowerBody.contains("api_key_invalid") || lowerBody.contains("api key not valid")) {
                        throw GeminiApiError.InvalidApiKey()
                    }
                    throw GeminiApiError.BadResponse("Помилка запиту до Gemini (HTTP 400): $detail")
                }
                401 -> throw GeminiApiError.InvalidApiKey()
                403 -> {
                    if (lowerBody.contains("api_key") && lowerBody.contains("invalid")) {
                        throw GeminiApiError.InvalidApiKey()
                    }
                    throw GeminiApiError.AccessDenied(
                        "Доступ заборонено (HTTP 403)$detailSuffix. Перевірте обмеження ключа та доступність Gemini API у вашому регіоні."
                    )
                }
                404 -> throw GeminiApiError.ModelNotFound(
                    modelNameForErrors ?: "unknown",
                    "Обрана модель (${modelNameForErrors ?: "unknown"}) недоступна або видалена$detailSuffix. Оновіть список і оберіть іншу модель."
                )
                429 -> {
                    val retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull()
                    if (isDailyQuotaMessage(lowerBody)) {
                        throw GeminiApiError.DailyQuotaExhausted(
                            "Вичерпано денну квоту Free Tier для цього проєкту$detailSuffix. Прогрес збережено — продовжити можна після оновлення квоти."
                        )
                    }
                    throw GeminiApiError.RateLimited(
                        retryAfterSeconds = retryAfter,
                        message = "Перевищено частоту запитів (HTTP 429)$detailSuffix. Спробуйте трохи пізніше."
                    )
                }
                in 500..599 -> throw GeminiApiError.ServerError(
                    code,
                    "Тимчасова помилка сервера Gemini (HTTP $code)$detailSuffix."
                )
                else -> throw GeminiApiError.BadResponse("Неочікувана відповідь Gemini (HTTP $code): $detail")
            }
        }
    }

    private fun isDailyQuotaMessage(lowerBody: String): Boolean {
        return lowerBody.contains("per_day") ||
            lowerBody.contains("per day") ||
            lowerBody.contains("daily") ||
            lowerBody.contains("generaterequestsperday") ||
            lowerBody.contains("quota exceeded for quota metric") && lowerBody.contains("day")
    }

    private fun extractApiMessage(body: String): String {
        val m = Regex(""""message"\s*:\s*"([^"]+)"""").find(body)
        return m?.groupValues?.getOrNull(1)?.take(200) ?: body.take(200)
    }
}
