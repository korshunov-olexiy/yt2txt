package com.yt2txt.app.data

import androidx.room.invalidationTrackerFlow
import androidx.room.withTransaction
import com.yt2txt.app.data.db.AppDatabase
import com.yt2txt.app.gemini.GeminiOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import com.yt2txt.app.asr.TranscriptCue
import com.yt2txt.app.data.db.DocumentStatus
import com.yt2txt.app.data.db.GeminiSegmentOutputEntity
import com.yt2txt.app.data.db.TranscriptDocumentEntity
import com.yt2txt.app.data.db.TranscriptSegmentEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class DocumentSnapshot(
    val document: TranscriptDocumentEntity,
    val cues: List<TranscriptCue>,
    val translation: Map<Int, String>,
    val proofread: Map<Int, String>,
    val playable: Boolean = false
)

// SQLite NOCASE only folds ASCII. Use literal GLOB character classes for Ukrainian pairs.
internal fun literalSearchPattern(query: String) = buildString {
    append('*')
    for (c in query.trim()) {
        val lower = c.lowercaseChar()
        val upper = c.uppercaseChar()
        when {
            c in "*?[" -> append("[$c]")
            lower != upper -> append("[$lower$upper]")
            else -> append(c)
        }
    }
    append('*')
}

class TranscriptRepository(
    private val db: AppDatabase,
    private val mediaSourceManager: MediaSourceManager
) {
    private val dao = db.transcriptDao()
    private val json = Json { ignoreUnknownKeys = true }

    fun observeAllDocuments(): Flow<List<TranscriptDocumentEntity>> = dao.observeAllDocuments()

    suspend fun getDocument(id: String): TranscriptDocumentEntity? = dao.getDocument(id)

    suspend fun insertDocuments(docs: List<TranscriptDocumentEntity>) = dao.insertDocuments(docs)

    // Never resurrect a deleted row or overwrite a concurrent rename.
    suspend fun updateDocument(doc: TranscriptDocumentEntity, initialTitle: String? = null) {
        db.withTransaction {
            val latest = dao.getDocument(doc.id) ?: return@withTransaction
            val title = if (initialTitle == latest.title) doc.title else latest.title
            dao.updateDocument(doc.copy(title = title))
        }
    }

    fun searchDocumentIds(query: String): Flow<List<String>> = dao.searchDocumentIds(
        literalSearchPattern(query), GeminiOperation.TRANSLATE_UK.promptVersion, GeminiOperation.PROOFREAD.promptVersion
    )

    fun observeSnapshot(id: String): Flow<DocumentSnapshot?> {
        var lastMedia: Pair<String?, String?>? = null
        var playable = false
        return db.invalidationTrackerFlow(
            "transcript_documents", "transcript_segments", "gemini_segment_outputs"
        ).map {
            val snapshot = db.withTransaction {
                val doc = dao.getDocument(id) ?: return@withTransaction null
                val cues = getCues(id)
                suspend fun outputs(op: GeminiOperation, language: String, selected: String?): Map<Int, String> {
                    val model = selected ?: dao.latestModel(id, doc.textVersion, op.storageKey, language, op.promptVersion)
                        ?: return emptyMap()
                    return getSavedGeminiSegments(id, doc.textVersion, op.storageKey, language, model, op.promptVersion)
                }
                DocumentSnapshot(
                    doc, cues,
                    outputs(GeminiOperation.TRANSLATE_UK, "uk", doc.translationModel),
                    outputs(GeminiOperation.PROOFREAD, doc.detectedLanguage ?: doc.requestedLanguage, null)
                )
            } ?: return@map null
            val media = snapshot.document.localMediaPath to snapshot.document.sourceUri
            if (media != lastMedia) {
                playable = mediaSourceManager.isPlayableSourceAvailable(media.first, media.second)
                lastMedia = media
            }
            snapshot.copy(playable = playable)
        }.flowOn(Dispatchers.IO)
    }

    suspend fun getCues(documentId: String): List<TranscriptCue> =
        dao.getSegments(documentId).map { TranscriptCue(it.segmentId, it.startMs, it.endMs, it.originalText) }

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
        db.withTransaction {
            val latest = checkNotNull(dao.getDocument(doc.id)) { "Запис уже видалено." }
            check(latest.textVersion == doc.textVersion) { "Версія тексту змінилася." }
            val version = if (dao.hasSegments(doc.id)) latest.textVersion + 1 else latest.textVersion
            dao.deleteOutputs(doc.id)
            dao.deleteSegmentsForDocument(doc.id)
            dao.insertSegments(entities)
            dao.updateDocument(latest.copy(
                textVersion = version, detectedLanguage = detectedLanguage, durationMs = durationMs,
                status = DocumentStatus.READY.name, stageMessage = null, errorMessage = null,
                translationStatus = null, translationModel = null, proofreadStatus = null,
                summaryText = null, summaryModel = null, previewLine = preview,
                updatedAtMs = System.currentTimeMillis()
            ))
        }
    }

    suspend fun selectProofreadModel(doc: TranscriptDocumentEntity, model: String) {
        db.withTransaction {
            dao.selectProofread(doc.id, doc.textVersion, doc.detectedLanguage ?: doc.requestedLanguage,
                GeminiOperation.PROOFREAD.promptVersion, model, System.currentTimeMillis())
            updateDocument(doc)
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

    suspend fun markInterruptedJobsOnStartup() = db.withTransaction {
        for (doc in dao.getInProgressDocuments()) {
            finishInterrupted(doc.id, false, "Обробку перервано системою. Повторіть операцію.")
        }
    }

    suspend fun finishInterrupted(id: String, cancelled: Boolean, message: String) {
        db.withTransaction {
            val doc = dao.getDocument(id) ?: return@withTransaction
            if (doc.status in setOf("READY", "RECORDED", "FAILED", "CANCELLED", "NEEDS_MANUAL_LANGUAGE")) return@withTransaction
            val status = when {
                dao.hasSegments(id) -> DocumentStatus.READY
                cancelled -> DocumentStatus.CANCELLED
                else -> DocumentStatus.FAILED
            }
            dao.updateDocument(doc.copy(
                status = status.name, stageMessage = null, errorMessage = message,
                translationStatus = if (doc.translationStatus == "IN_PROGRESS") "PARTIAL" else doc.translationStatus,
                proofreadStatus = if (doc.proofreadStatus == "IN_PROGRESS") "PARTIAL" else doc.proofreadStatus,
                updatedAtMs = System.currentTimeMillis()
            ))
        }
    }

    suspend fun discardImport(source: ImportedMediaSource) {
        source.localCopyPath?.let { if (!dao.usesPath(it)) mediaSourceManager.deletePrivateCopy(it) }
        source.persistedUri?.let { uri ->
            mediaSourceManager.releaseIfUnused(uri, finishDraft = true) { dao.usesUri(uri) }
        }
    }

    suspend fun deleteLocalMediaCopyOnly(documentId: String) {
        val doc = dao.getDocument(documentId) ?: return
        check(mediaSourceManager.deletePrivateCopy(doc.localMediaPath)) {
            "Не вдалося видалити аудіофайл. Перевірте доступ до сховища. Шлях збережено."
        }
        db.withTransaction {
            val latest = dao.getDocument(documentId) ?: return@withTransaction
            if (latest.localMediaPath == doc.localMediaPath) dao.updateDocument(latest.copy(
                localMediaPath = null,
                localMediaNote = "Локальну копію аудіо видалено. Текст розшифровки збережено.",
                updatedAtMs = System.currentTimeMillis()
            ))
        }
    }

    suspend fun deleteDocumentCompletely(documentId: String) {
        val doc = dao.getDocument(documentId) ?: return
        if (doc.localMediaPath != null) deleteLocalMediaCopyOnly(documentId)
        mediaSourceManager.cleanupTaskWorkDir(documentId)
        mediaSourceManager.checkpointFile(documentId).delete()
        dao.deleteDocument(documentId)
        doc.sourceUri?.let { uri ->
            mediaSourceManager.releaseIfUnused(uri, finishDraft = false) { dao.usesUri(uri) }
        }
    }

    suspend fun renameDocument(documentId: String, newTitle: String) {
        val clean = newTitle.trim().take(120)
        if (clean.isNotEmpty()) dao.rename(documentId, clean, System.currentTimeMillis())
    }

    suspend fun clearDocumentError(documentId: String) = dao.clearError(documentId)
}
