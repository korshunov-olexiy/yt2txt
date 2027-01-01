package com.yt2txt.app.data

import android.app.Application
import androidx.room.Room
import com.yt2txt.app.asr.ModelAssetManager
import com.yt2txt.app.asr.TranscriptCue
import com.yt2txt.app.audio.AudioDecoder
import com.yt2txt.app.audio.AudioDecodeException
import com.yt2txt.app.audio.WavFileWriter
import com.yt2txt.app.data.db.AppDatabase
import com.yt2txt.app.data.db.DocumentStatus
import com.yt2txt.app.data.db.GeminiSegmentOutputEntity
import com.yt2txt.app.data.db.TranscriptDocumentEntity
import com.yt2txt.app.gemini.GeminiApiClient
import com.yt2txt.app.gemini.GeminiFreeTierCatalog
import com.yt2txt.app.gemini.GeminiSettingsStore
import com.yt2txt.app.network.UrlDownloadManager
import com.yt2txt.app.worker.JobOrchestrator
import com.yt2txt.app.worker.StartResult
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DocumentFlowTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TranscriptRepository
    private lateinit var media: MediaSourceManager
    private lateinit var queue: JobOrchestrator
    private lateinit var decoder: AudioDecoder
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val docs = listOf("A", "B", "C").map {
        TranscriptDocumentEntity(id = it, title = it, sourceType = "URL", createdAtMs = 1, updatedAtMs = 1)
    }
    private val cue = TranscriptCue(1, 0, 1000, "First")

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        media = MediaSourceManager(app)
        repo = TranscriptRepository(db, media)
        decoder = AudioDecoder(app)
        val catalog = app.assets.open("gemini_free_tier_catalog.json").bufferedReader().use { it.readText() }
        queue = JobOrchestrator(app, scope, repo, media, ModelAssetManager(app), decoder,
            UrlDownloadManager(), GeminiApiClient(), GeminiFreeTierCatalog.parse(catalog), GeminiSettingsStore(app))
    }

    @After
    fun cleanup() {
        scope.cancel()
        db.close()
    }

    private suspend fun awaitIdle() {
        withTimeout(10000) { scope.coroutineContext[Job]!!.children.toList().joinAll() }
        assertFalse(queue.isBusy())
        assertFalse(queue.activeJob.value.isRunning)
    }

    @Test
    fun cancelSecondKeepsCompletedFirstAndRejectsLaunchUntilCleanupEnds() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cleanupGate = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val result = queue.submit(docs.map { it.id }, docs) { doc ->
            calls.add(doc.id)
            queue.updateStage(doc.id, doc.title, "work", null, DocumentStatus.DOWNLOADING)
            if (doc.id == "A") repo.saveTranscriptAtomically(doc, listOf(cue), "en", 1000)
            else {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { cleanupGate.await() }
                }
            }
        }
        assertTrue(result is StartResult.Started)
        withTimeout(10000) { started.await() }
        queue.cancelActiveJob()
        try {
            assertTrue(queue.retryOrSelectLanguage("C") is StartResult.Rejected)
        } finally {
            cleanupGate.complete(Unit)
        }
        awaitIdle()
        assertEquals(listOf("A", "B"), calls)
        assertEquals(listOf("READY", "CANCELLED", "CANCELLED"), docs.map { repo.getDocument(it.id)?.status })
        assertNull(repo.getDocument("A")?.errorMessage)
    }

    @Test
    fun removedItemIsSkippedAndLastFailureClearsProgress() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        queue.submit(docs.map { it.id }, docs) { doc ->
            calls.add(doc.id)
            queue.updateStage(doc.id, doc.title, "work", null, DocumentStatus.DOWNLOADING)
            if (doc.id == "A") {
                started.complete(Unit)
                gate.await()
                repo.saveTranscriptAtomically(doc, listOf(cue), "en", 1000)
            } else error("network")
        }
        withTimeout(10000) { started.await() }
        queue.delete("C")
        val voice = media.newRecordingFile()
        val writer = WavFileWriter(voice)
        writer.writePcm16(ShortArray(16000), 16000)
        val recorded = queue.registerRecording(voice, writer.finish(), "uk")
        gate.complete(Unit)
        awaitIdle()
        assertEquals(listOf("A", "B"), calls)
        assertNull(repo.getDocument("C"))
        assertEquals("FAILED", repo.getDocument("B")?.status)
        assertEquals("RECORDED", repo.getDocument(recorded)?.status)
        assertNull(repo.getDocument(recorded)?.errorMessage)
        assertEquals(voice.absolutePath, repo.getDocument(recorded)?.localMediaPath)
        assertTrue(voice.isFile)
    }

    @Test
    fun activeDeletionWaitsForWorkerAndNeverResurrectsTheRow() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var seenDuringCleanup = false
        queue.submit(listOf("A"), docs.take(1)) { doc ->
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    seenDuringCleanup = repo.getDocument(doc.id) != null
                    repo.updateDocument(doc)
                }
            }
        }
        withTimeout(10000) { started.await() }
        withTimeout(10000) { queue.delete("A") }
        awaitIdle()
        assertTrue(seenDuringCleanup)
        assertNull(repo.getDocument("A"))
    }

    private fun output(id: Int, text: String) = GeminiSegmentOutputEntity(
        documentId = "A", textVersion = 1, operation = "TRANSLATE_UK", targetLang = "uk",
        modelName = "models/m", promptVersion = 1, segmentId = id, outputText = text, savedAtMs = 2
    )

    @Test
    fun duplicateSegmentRollsBackDocumentSegmentsAndDerivedResults() = runBlocking {
        val doc = docs.first()
        repo.insertDocuments(listOf(doc))
        repo.saveTranscriptAtomically(doc, listOf(cue), "en", 1000)
        repo.updateDocument(repo.getDocument("A")!!.copy(summaryText = "Summary", translationModel = "models/m"))
        repo.saveGeminiSegmentsAtomically(listOf(output(1, "Перший")))
        repo.renameDocument("A", "Новий заголовок")
        val old = repo.getDocument("A")
        val error = runCatching { repo.saveTranscriptAtomically(doc, listOf(cue, cue), "uk", 4000) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(old, repo.getDocument("A"))
        assertEquals(listOf(cue), repo.getCues("A"))
        assertEquals("Перший", repo.observeSnapshot("A").first()!!.translation[1])
        repo.saveTranscriptAtomically(doc, listOf(cue.copy(text = "Changed")), "en", 2000)
        val updated = repo.observeSnapshot("A").first()!!
        assertEquals(2, updated.document.textVersion)
        assertEquals("Новий заголовок", updated.document.title)
        assertEquals("READY", updated.document.status)
        assertNull(updated.document.summaryText)
        assertTrue(updated.translation.isEmpty())
        assertTrue(repo.getSavedGeminiSegments("A", 1, "TRANSLATE_UK", "uk", "models/m", 1).isEmpty())
    }

    @Test
    fun searchesThousandCuesAndOutputsByCaseAndLiteralCharacters() = runBlocking {
        repo.insertDocuments(docs.take(1))
        val cues = (1..1000).map { cue.copy(segmentId = it, text = if (it == 998) "ЇЖАК Ґанок Єнот" else "row $it") }
        repo.saveTranscriptAtomically(docs.first(), cues, "en", 1000000)
        repo.updateDocument(repo.getDocument("A")!!.copy(translationModel = "models/m"))
        repo.saveGeminiSegmentsAtomically((1..1000).map { output(it, if (it == 1000) "Знижка 35%_*?[]" else "рядок") } +
            listOf(output(1, "Архів").copy(textVersion = 0), output(2, "Архів").copy(promptVersion = 3),
                output(3, "Архів").copy(targetLang = "es"), output(4, "Архів").copy(modelName = "models/old")))
        for (q in listOf("їжак ґАНОК єнот", "зниЖКА", "%_*?[]")) {
            assertEquals(q, listOf("A"), repo.searchDocumentIds(q).first())
        }
        for (q in listOf("архів", "ро%", "ря_ок", "р*к")) assertTrue(repo.searchDocumentIds(q).first().isEmpty())
        assertEquals("рядок", repo.observeSnapshot("A").first()!!.translation[1])
    }

    @Test
    fun wavPartialReadsAreExactAndPrematureEofFails() = runBlocking {
        val wav = media.newRecordingFile()
        val pcm = File(wav.parentFile, "test.pcm")
        val samples = ShortArray(16000) { (it * 127).toShort() }
        WavFileWriter(wav).apply {
            writePcm16(samples, samples.size)
            finish()
        }
        val bytes = wav.readBytes()
        for (limit in listOf(127, 511, 513)) {
            val source = object : ByteArrayInputStream(bytes) {
                override fun read(buffer: ByteArray, off: Int, len: Int): Int = super.read(buffer, off, minOf(len, limit))
            }
            assertEquals(16000L, decoder.decodeWavStream(source, pcm)!!.totalSamples)
            assertArrayEquals(bytes.copyOfRange(44, bytes.size), pcm.readBytes())
        }
        val short = ByteArrayInputStream(bytes.copyOf(bytes.size - 1))
        assertTrue(runCatching { decoder.decodeWavStream(short, pcm) }.exceptionOrNull() is AudioDecodeException)
    }

    @Test
    fun cannotDeleteAnExternalFileOrForgetItsPath() = runBlocking {
        val file = File(media.privateMediaDir().parentFile, "media-sibling.wav").apply { writeText("test") }
        repo.insertDocuments(listOf(docs.first().copy(localMediaPath = file.absolutePath)))
        assertTrue(runCatching { repo.deleteLocalMediaCopyOnly("A") }.isFailure)
        assertTrue(file.isFile)
        assertEquals(file.absolutePath, repo.getDocument("A")?.localMediaPath)
    }
}
