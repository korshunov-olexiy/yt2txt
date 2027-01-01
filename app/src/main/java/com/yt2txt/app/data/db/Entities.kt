package com.yt2txt.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class DocumentSourceType {
    MICROPHONE,
    LOCAL_FILE,
    URL,
    YOUTUBE
}

enum class DocumentStatus {
    RECORDED,
    PREPARING,
    DOWNLOADING,
    DECODING,
    DETECTING_LANGUAGE,
    TRANSCRIBING,
    NEEDS_MANUAL_LANGUAGE,
    READY,
    TRANSLATING,
    FAILED,
    CANCELLED
}

@Entity(tableName = "transcript_documents")
data class TranscriptDocumentEntity(
    @PrimaryKey
    val id: String,
    val title: String,
    val sourceType: String,
    val sourceUri: String? = null,
    val sourceUrl: String? = null,
    val localMediaPath: String? = null,
    val localMediaNote: String? = null,
    val requestedLanguage: String = "auto",
    val detectedLanguage: String? = null,
    val durationMs: Long = 0L,
    val textVersion: Int = 1,
    val status: String = DocumentStatus.PREPARING.name,
    val stageMessage: String? = null,
    val errorMessage: String? = null,
    val previewLine: String = "",
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val translationStatus: String? = null, // NONE, PARTIAL, COMPLETED, FAILED
    val translationModel: String? = null,
    val proofreadStatus: String? = null,
    val summaryText: String? = null,
    val summaryModel: String? = null
)

@Entity(
    tableName = "transcript_segments",
    foreignKeys = [
        ForeignKey(
            entity = TranscriptDocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["documentId", "segmentId"], unique = true)]
)
data class TranscriptSegmentEntity(
    @PrimaryKey(autoGenerate = true)
    val rowId: Long = 0L,
    val documentId: String,
    val segmentId: Int,
    val startMs: Long,
    val endMs: Long,
    val originalText: String,
    val wordsJson: String = "[]"
)

/**
 * Atomic per-segment persisted Gemini outputs keyed by:
 * (documentId, textVersion, operation, targetLang, modelName, promptVersion, segmentId)
 * Enables exact resume after failure at batch N of M without reprocessing batches 1..(N-1).
 */
@Entity(
    tableName = "gemini_segment_outputs",
    foreignKeys = [
        ForeignKey(
            entity = TranscriptDocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(
            value = ["documentId", "textVersion", "operation", "targetLang", "modelName", "promptVersion", "segmentId"],
            unique = true
        ),
        Index(value = ["documentId"])
    ]
)
data class GeminiSegmentOutputEntity(
    @PrimaryKey(autoGenerate = true)
    val rowId: Long = 0L,
    val documentId: String,
    val textVersion: Int,
    val operation: String, // TRANSLATE_UK, PROOFREAD
    val targetLang: String,
    val modelName: String,
    val promptVersion: Int,
    val segmentId: Int,
    val outputText: String,
    val savedAtMs: Long
)
