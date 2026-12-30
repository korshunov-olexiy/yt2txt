package com.yt2txt.app.gemini

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate

@Serializable
data class FreeTierCatalogMetadata(
    val schemaVersion: Int,
    val verifiedAt: String,
    val validUntil: String,
    val sourceUrl: String,
    val notes: String = "",
    val allowedFreeTierTextModels: List<AllowedFreeTierModel>
)

@Serializable
data class AllowedFreeTierModel(
    val modelId: String,
    val freeInput: Boolean,
    val freeOutput: Boolean,
    val supportsStructuredJson: Boolean = true
)

@Serializable
data class GeminiModelInfo(
    val name: String, // e.g. "models/gemini-3.8-flash"
    val modelId: String, // e.g. "gemini-3.8-flash"
    val displayName: String,
    val description: String = "",
    val inputTokenLimit: Int = 0,
    val outputTokenLimit: Int = 0,
    val supportedGenerationMethods: List<String> = emptyList(),
    val supportsStructuredJson: Boolean = true
)

@Serializable
data class CachedGeminiModels(
    val models: List<GeminiModelInfo>,
    val updatedAtMs: Long,
    val catalogVerifiedAt: String,
    val catalogValidUntil: String
)

sealed class CatalogValidationResult {
    data class Valid(
        val eligibleModels: List<GeminiModelInfo>,
        val excludedNonTextCount: Int,
        val excludedPaidOrUnknownCount: Int,
        val catalogVerifiedAt: String,
        val catalogValidUntil: String
    ) : CatalogValidationResult()

    data class StaleCatalog(
        val verifiedAt: String,
        val validUntil: String,
        val sourceUrl: String
    ) : CatalogValidationResult()
}

class GeminiFreeTierCatalog(
    private val metadata: FreeTierCatalogMetadata,
    private val todayProvider: () -> LocalDate = { LocalDate.now() }
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        private val EXCLUDED_NAME_MARKERS = listOf(
            "embedding",
            "aqa",
            "imagen",
            "veo",
            "-tts",
            "image",
            "audio",
            "-live",
            "transcribe",
            "robotics",
            "decision",
            "nano-banana",
            "omni",
            "customtools",
            "vision-only"
        )

        fun parse(jsonText: String, todayProvider: () -> LocalDate = { LocalDate.now() }): GeminiFreeTierCatalog {
            val meta = json.decodeFromString<FreeTierCatalogMetadata>(jsonText)
            return GeminiFreeTierCatalog(meta, todayProvider)
        }

        fun normalizeModelId(resourceName: String): String {
            return resourceName.trim().removePrefix("models/").lowercase()
        }

        fun normalizeResourceName(nameOrId: String): String {
            val clean = nameOrId.trim().removePrefix("/")
            return if (clean.startsWith("models/")) clean else "models/$clean"
        }
    }

    val verifiedAt: String get() = metadata.verifiedAt
    val validUntil: String get() = metadata.validUntil
    val sourceUrl: String get() = metadata.sourceUrl

    fun isStale(): Boolean {
        val expiry = try {
            LocalDate.parse(metadata.validUntil)
        } catch (_: Exception) {
            return true
        }
        return todayProvider().isAfter(expiry)
    }

    fun isAllowedFreeTierModel(modelNameOrId: String): Boolean {
        if (isStale()) return false
        val id = normalizeModelId(modelNameOrId)
        val entry = metadata.allowedFreeTierTextModels.firstOrNull {
            it.modelId.equals(id, ignoreCase = true)
        } ?: return false
        return entry.freeInput && entry.freeOutput
    }

    fun filterLiveModels(rawModels: List<GeminiModelInfo>): CatalogValidationResult {
        if (isStale()) {
            return CatalogValidationResult.StaleCatalog(
                verifiedAt = metadata.verifiedAt,
                validUntil = metadata.validUntil,
                sourceUrl = metadata.sourceUrl
            )
        }

        val allowedMap = metadata.allowedFreeTierTextModels
            .filter { it.freeInput && it.freeOutput }
            .associateBy { it.modelId.lowercase() }

        val eligible = mutableListOf<GeminiModelInfo>()
        var excludedNonText = 0
        var excludedPaidOrUnknown = 0

        for (model in rawModels) {
            val id = normalizeModelId(model.name)
            val supportsGenerateContent = model.supportedGenerationMethods.any {
                it.equals("generateContent", ignoreCase = true)
            }
            val isGeminiFamily = id.startsWith("gemini-")
            val hasExcludedMarker = EXCLUDED_NAME_MARKERS.any { marker -> id.contains(marker) }
            val hasTokenLimits = model.inputTokenLimit > 0 && model.outputTokenLimit > 0

            if (!supportsGenerateContent || !isGeminiFamily || hasExcludedMarker || !hasTokenLimits) {
                excludedNonText++
                continue
            }

            val allowedEntry = allowedMap[id]
            if (allowedEntry == null) {
                excludedPaidOrUnknown++
                continue
            }

            eligible.add(
                model.copy(
                    name = normalizeResourceName(model.name),
                    modelId = id,
                    supportsStructuredJson = allowedEntry.supportsStructuredJson
                )
            )
        }

        return CatalogValidationResult.Valid(
            eligibleModels = eligible.sortedBy { it.displayName.lowercase() },
            excludedNonTextCount = excludedNonText,
            excludedPaidOrUnknownCount = excludedPaidOrUnknown,
            catalogVerifiedAt = metadata.verifiedAt,
            catalogValidUntil = metadata.validUntil
        )
    }
}
