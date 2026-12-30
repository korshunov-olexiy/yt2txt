package com.yt2txt.app.data

import com.yt2txt.app.asr.TimedWord
import com.yt2txt.app.asr.TranscriptCue
import com.yt2txt.app.data.db.DocumentStatus
import com.yt2txt.app.data.db.GeminiSegmentOutputEntity
import com.yt2txt.app.data.db.TranscriptDao
import com.yt2txt.app.data.db.TranscriptDocumentEntity
import com.yt2txt.app.data.db.TranscriptSegmentEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class TranscriptRepository(
    private val dao: TranscriptDao,
    private val mediaSourceManager: MediaSourceManager
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun observeAllDocuments(): Flow<List<TranscriptDocumentEntity>> = dao.observeAllDocuments()

    fun observeDocument(id: String): Flow<TranscriptDocumentEntity?> = dao.observeDocument(id)

    suspend fun getDocument(id: String): TranscriptDocumentEntity? = dao.getDocument(id)

    suspend fun upsertDocument(doc: TranscriptDocumentEntity) = dao.upsertDocument(doc)

    suspend fun searchDocumentIds(query: String): Set<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptySet()
        return dao.searchDocumentIds(trimmed).toSet()
    }

    fun observeCues(documentId: String): Flow<List<TranscriptCue>> {
        return dao.observeSegments(documentId).map { list ->
            list.map { it.toCue() }
        }
    }

    suspend fun getCues(documentId: String): List<TranscriptCue> {
        return dao.getSegments(documentId).map { it.toCue() }
    }

    suspend fun saveTranscriptAtomically(
        doc: TranscriptDocumentEntity,
        cues: List<TranscriptCue>,
        detectedLanguage: String,
        durationMs: Long
    ) {
        val entities = cues.map { cue ->
            TranscriptSegmentEntity(
                documentId = doc.id,
                segmentId = cue.segmentId,
                startMs = cue.startMs,
                endMs = cue.endMs,
                originalText = cue.text,
                wordsJson = json.encodeToString(cue.words)
            )
        }
        val preview = cues.firstOrNull()?.text.orEmpty().take(160)
        val updated = doc.copy(
            detectedLanguage = detectedLanguage,
            durationMs = durationMs,
            status = DocumentStatus.READY.name,
            stageMessage = null,
            errorMessage = null,
            previewLine = preview,
            updatedAtMs = System.currentTimeMillis()
        )
        dao.upsertDocument(updated)
        dao.replaceSegmentsAtomically(doc.id, entities)
    }

    fun observeTranslationMap(documentId: String, textVersion: Int, modelName: String?): Flow<Map<Int, String>> {
        return dao.observeLatestGeminiOutputs(documentId, textVersion, "TRANSLATE_UK").map { list ->
            val filtered = if (!modelName.isNullOrBlank()) {
                list.filter { it.modelName == modelName }
            } else {
                val latestModel = list.firstOrNull()?.modelName
                if (latestModel != null) list.filter { it.modelName == latestModel } else list
            }
            filtered.associate { it.segmentId to it.outputText }
        }
    }

    fun observeProofreadMap(documentId: String, textVersion: Int): Flow<Map<Int, String>> {
        return dao.observeLatestGeminiOutputs(documentId, textVersion, "PROOFREAD").map { list ->
            val latestModel = list.firstOrNull()?.modelName
            val filtered = if (latestModel != null) list.filter { it.modelName == latestModel } else list
            filtered.associate { it.segmentId to it.outputText }
        }
    }

    suspend fun getSavedGeminiSegments(
        documentId: String,
        textVersion: Int,
        operation: String,
        targetLang: String,
        modelName: String,
        promptVersion: Int
    ): Map<Int, String> {
        return dao.getGeminiOutputs(
            documentId = documentId,
            textVersion = textVersion,
            operation = operation,
            targetLang = targetLang,
            modelName = modelName,
            promptVersion = promptVersion
        ).associate { it.segmentId to it.outputText }
    }

    suspend fun saveGeminiSegmentsAtomically(outputs: List<GeminiSegmentOutputEntity>) {
        if (outputs.isNotEmpty()) {
            dao.upsertGeminiOutputs(outputs)
        }
    }

    suspend fun markInterruptedJobsOnStartup() {
        val stale = dao.getInProgressDocuments()
        val now = System.currentTimeMillis()
        for (doc in stale) {
            val existingCues = dao.getSegments(doc.id)
            val recovered = if (existingCues.isNotEmpty()) {
                doc.copy(
                    status = DocumentStatus.READY.name,
                    stageMessage = null,
                    translationStatus = if (doc.translationStatus == "IN_PROGRESS") "PARTIAL" else doc.translationStatus,
                    errorMessage = "Попередню операцію перервано системою. Ви можете продовжити з останнього збереженого етапу.",
                    updatedAtMs = now
                )
            } else {
                doc.copy(
                    status = DocumentStatus.FAILED.name,
                    stageMessage = null,
                    errorMessage = "Обробку було перервано системою. Натисніть «Повторити», щоб відновити.",
                    updatedAtMs = now
                )
            }
            dao.upsertDocument(recovered)
        }
    }

    suspend fun deleteLocalMediaCopyOnly(documentId: String): Boolean {
        val doc = dao.getDocument(documentId) ?: return false
        val deleted = mediaSourceManager.deletePrivateCopy(doc.localMediaPath)
        dao.upsertDocument(
            doc.copy(
                localMediaPath = null,
                localMediaNote = "Локальну копію аудіо видалено. Текст розшифровки збережено.",
                updatedAtMs = System.currentTimeMillis()
            )
        )
        return deleted
    }

    suspend fun deleteDocumentCompletely(documentId: String) {
        val doc = dao.getDocument(documentId)
        if (doc != null) {
            mediaSourceManager.deletePrivateCopy(doc.localMediaPath)
            mediaSourceManager.cleanupTaskWorkDir(documentId)
        }
        dao.deleteDocument(documentId)
    }

    suspend fun renameDocument(documentId: String, newTitle: String) {
        val doc = dao.getDocument(documentId) ?: return
        val clean = newTitle.trim().take(120)
        if (clean.isEmpty()) return
        dao.upsertDocument(doc.copy(title = clean, updatedAtMs = System.currentTimeMillis()))
    }

    suspend fun clearDocumentError(documentId: String) {
        val doc = dao.getDocument(documentId) ?: return
        if (doc.errorMessage != null) {
            dao.upsertDocument(doc.copy(errorMessage = null, updatedAtMs = System.currentTimeMillis()))
        }
    }

    private fun TranscriptSegmentEntity.toCue(): TranscriptCue {
        val words = try {
            json.decodeFromString<List<TimedWord>>(wordsJson)
        } catch (_: Exception) {
            emptyList()
        }
        return TranscriptCue(
            segmentId = segmentId,
            startMs = startMs,
            endMs = endMs,
            text = originalText,
            words = words
        )
    }
}
