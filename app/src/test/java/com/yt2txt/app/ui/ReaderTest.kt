package com.yt2txt.app.ui

import androidx.compose.ui.unit.dp
import com.yt2txt.app.leftPaneWidth
import com.yt2txt.app.asr.TranscriptCue
import com.yt2txt.app.data.DocumentSnapshot
import com.yt2txt.app.data.db.TranscriptDocumentEntity
import com.yt2txt.app.ui.screens.SearchHit
import com.yt2txt.app.ui.screens.cueAt
import com.yt2txt.app.ui.screens.findMatches
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class ReaderTest {
    private val cues = listOf(TranscriptCue(1, 20, 800, "one"), TranscriptCue(2, 1000, 1823, "two"))
    private val data = DocumentSnapshot(
        TranscriptDocumentEntity(id = "1", title = "title", sourceType = "LOCAL_FILE",
            createdAtMs = 1, updatedAtMs = 1, summaryText = "Ліс\nУ лісі ліс."),
        cues, mapOf(1 to "один"), mapOf(1 to "One.", 2 to "Two.")
    )

    @Test
    fun bothPanesMustFitAroundTheHingeAndWithLargeFonts() {
        assertNull(leftPaneWidth(360.dp, 1f))
        assertNull(leftPaneWidth(600.dp, 1f))
        assertEquals(320.dp, leftPaneWidth(720.dp, 1f))
        assertNull(leftPaneWidth(720.dp, 1f, 290.dp, 10.dp))
        assertNull(leftPaneWidth(720.dp, 1f, 398.dp, 8.dp))
        assertEquals(420.dp, leftPaneWidth(850.dp, 1.3f, 420.dp, 10.dp))
        assertNull(leftPaneWidth(850.dp, 2f, 420.dp, 10.dp))
    }

    @Test
    fun outputFormatsRetainTimingsRegardlessOfDeviceLocale() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val srt = OutputRequest(data, "proofread.srt", OutputAction.SAVE).render()
            assertTrue(srt.contains("00:00:01,000 --> 00:00:01,823\nTwo."))
            assertTrue(OutputRequest(data, "json", OutputAction.SAVE).render().contains("00:00:00,020"))
            assertEquals("One.\nTwo.\n", OutputRequest(data, "proofread.txt", OutputAction.SHARE).render())
            val partial = OutputRequest(data, "uk.txt", OutputAction.COPY)
            assertEquals(1, partial.replacements?.size)
            assertEquals("один\ntwo\n", partial.render())
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun playbackUsesLastStartedCueAndHandlesGaps() {
        assertEquals(-1, cueAt(cues, 0))
        assertEquals(0, cueAt(cues, 20))
        assertEquals(0, cueAt(cues, 999))
        assertEquals(1, cueAt(cues, 1000))
        assertEquals(1, cueAt(cues, 1900))
    }

    @Test
    fun summaryMatchesCountOccurrencesAndSelectTheirOffsets() {
        val hits = findMatches(data.document.summaryText!!.lines(), "ЛІС")
        assertEquals(listOf(SearchHit(0, 0), SearchHit(1, 2), SearchHit(1, 7)), hits)
        assertTrue(findMatches(listOf("one", "two"), "ліс").isEmpty())
    }
}
