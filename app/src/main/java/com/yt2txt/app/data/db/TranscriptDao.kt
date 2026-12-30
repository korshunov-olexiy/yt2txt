package com.yt2txt.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface TranscriptDao {

    @Query("SELECT * FROM transcript_documents ORDER BY createdAtMs DESC")
    fun observeAllDocuments(): Flow<List<TranscriptDocumentEntity>>

    @Query("SELECT * FROM transcript_documents WHERE id = :id")
    fun observeDocument(id: String): Flow<TranscriptDocumentEntity?>

    @Query("SELECT * FROM transcript_documents WHERE id = :id")
    suspend fun getDocument(id: String): TranscriptDocumentEntity?

    @Query("SELECT * FROM transcript_documents WHERE status IN ('PREPARING', 'DOWNLOADING', 'DECODING', 'DETECTING_LANGUAGE', 'TRANSCRIBING', 'TRANSLATING')")
    suspend fun getInProgressDocuments(): List<TranscriptDocumentEntity>

    // True SQLite UPSERT (ON CONFLICT DO UPDATE) — NEVER triggers ON DELETE CASCADE on child segments/translations!
    @Upsert
    suspend fun upsertDocument(doc: TranscriptDocumentEntity)

    @Update
    suspend fun updateDocument(doc: TranscriptDocumentEntity)

    @Query("DELETE FROM transcript_documents WHERE id = :id")
    suspend fun deleteDocument(id: String)

    @Query("SELECT * FROM transcript_segments WHERE documentId = :documentId ORDER BY segmentId ASC")
    fun observeSegments(documentId: String): Flow<List<TranscriptSegmentEntity>>

    @Query("SELECT * FROM transcript_segments WHERE documentId = :documentId ORDER BY segmentId ASC")
    suspend fun getSegments(documentId: String): List<TranscriptSegmentEntity>

    @Query("DELETE FROM transcript_segments WHERE documentId = :documentId")
    suspend fun deleteSegmentsForDocument(documentId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegments(segments: List<TranscriptSegmentEntity>)

    @Transaction
    suspend fun replaceSegmentsAtomically(documentId: String, segments: List<TranscriptSegmentEntity>) {
        deleteSegmentsForDocument(documentId)
        insertSegments(segments)
    }

    @Query(
        """
        SELECT * FROM gemini_segment_outputs
        WHERE documentId = :documentId
          AND textVersion = :textVersion
          AND operation = :operation
          AND targetLang = :targetLang
          AND modelName = :modelName
          AND promptVersion = :promptVersion
        ORDER BY segmentId ASC
        """
    )
    suspend fun getGeminiOutputs(
        documentId: String,
        textVersion: Int,
        operation: String,
        targetLang: String,
        modelName: String,
        promptVersion: Int
    ): List<GeminiSegmentOutputEntity>

    @Query(
        """
        SELECT * FROM gemini_segment_outputs
        WHERE documentId = :documentId
          AND textVersion = :textVersion
          AND operation = :operation
        ORDER BY savedAtMs DESC, segmentId ASC
        """
    )
    fun observeLatestGeminiOutputs(
        documentId: String,
        textVersion: Int,
        operation: String
    ): Flow<List<GeminiSegmentOutputEntity>>

    @Upsert
    suspend fun upsertGeminiOutputs(outputs: List<GeminiSegmentOutputEntity>)

    @Query(
        """
        SELECT DISTINCT d.id FROM transcript_documents d
        LEFT JOIN transcript_segments s ON d.id = s.documentId
        LEFT JOIN gemini_segment_outputs g ON d.id = g.documentId
        WHERE d.title LIKE '%' || :query || '%'
           OR s.originalText LIKE '%' || :query || '%'
           OR g.outputText LIKE '%' || :query || '%'
           OR d.summaryText LIKE '%' || :query || '%'
        """
    )
    suspend fun searchDocumentIds(query: String): List<String>
}
