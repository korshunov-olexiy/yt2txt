package com.yt2txt.app.asr

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TranscriptionCheckpointTest {
    @Test
    fun truncatedRecordIsIgnoredAndChangingAudioInvalidatesCheckpoint() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val pcm = File(dir, "a.pcm").apply { writeBytes(ByteArray(64000)) }
            val log = File(dir, "checkpoint")
            val first = TranscriptionCheckpoint.open(log, pcm, "uk")
            first.words.add(TinyAsrWord("Привіт", 0.2, 0.8))
            first.commit(16000)
            val intact = log.length()
            log.appendBytes(ByteArray(7))
            val second = TranscriptionCheckpoint.open(log, pcm, "uk")
            assertEquals(16000L, second.nextSample)
            assertEquals(first.words, second.words)
            assertEquals(intact, log.length())
            pcm.writeBytes(ByteArray(64000) { 1 })
            val changed = TranscriptionCheckpoint.open(log, pcm, "uk")
            assertTrue(changed.words.isEmpty())
            assertEquals(0L, changed.nextSample)
        } finally {
            dir.deleteRecursively()
        }
    }
}
