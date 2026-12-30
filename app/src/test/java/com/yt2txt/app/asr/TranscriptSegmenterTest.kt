package com.yt2txt.app.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptSegmenterTest {

    @Test
    fun leadingSilence61Seconds_doesNotShiftFirstTimestampToZero() {
        val words = listOf(
            TinyAsrWord(text = "Привіт", start = 61.20, end = 61.65),
            TinyAsrWord(text = "світ.", start = 61.70, end = 62.10)
        )
        val cues = TranscriptSegmenter.buildSegments(words, durationMs = 65_000L)
        assertEquals(1, cues.size)
        assertEquals(1, cues[0].segmentId)
        assertEquals(61_200L, cues[0].startMs)
        assertEquals(62_100L, cues[0].endMs)
        assertEquals("Привіт світ.", cues[0].text)
        assertEquals("00:01:01,200", TranscriptSegmenter.formatSrtTimestamp(cues[0].startMs))
    }

    @Test
    fun initialAudioOffsetRelativeToVideo_isPreserved() {
        val words = listOf(
            TinyAsrWord(text = "Hello", start = 0.50, end = 0.90),
            TinyAsrWord(text = "world.", start = 0.95, end = 1.40)
        )
        val cues = TranscriptSegmenter.buildSegments(words, durationMs = 5_000L, initialOffsetMs = 1_250L)
        assertEquals(1, cues.size)
        assertEquals(1_750L, cues[0].startMs)
        assertEquals(2_650L, cues[0].endMs)
    }

    @Test
    fun pauseOver750Ms_andJoinFlag_andPunctuation_areRespected() {
        val words = listOf(
            TinyAsrWord(text = "Good", start = 1.0, end = 1.3),
            TinyAsrWord(text = "morning", start = 1.35, end = 1.7),
            TinyAsrWord(text = ",", start = 1.7, end = 1.75, join = true),
            TinyAsrWord(text = "friend.", start = 1.8, end = 2.2),
            TinyAsrWord(text = "Next", start = 2.3, end = 2.6),
            TinyAsrWord(text = "after", start = 3.6, end = 3.9), // pause 1000ms > 750ms
            TinyAsrWord(text = "pause", start = 3.95, end = 4.3)
        )
        val cues = TranscriptSegmenter.buildSegments(words, durationMs = 10_000L)
        assertEquals(3, cues.size)
        assertEquals("Good morning, friend.", cues[0].text)
        assertEquals("Next", cues[1].text)
        assertEquals("after pause", cues[2].text)

        // Verify strict monotonicity, positive duration, no overlaps
        for (i in cues.indices) {
            assertTrue(cues[i].endMs > cues[i].startMs)
            assertEquals(i + 1, cues[i].segmentId)
            if (i > 0) {
                assertTrue(cues[i].startMs >= cues[i - 1].endMs)
            }
        }
    }

    @Test(expected = IllegalStateException::class)
    fun totalSilence_throwsInsteadOfEmptySuccess() {
        TranscriptSegmenter.buildSegments(emptyList(), durationMs = 10_000L)
    }

    @Test
    fun exportYt2TxtJson_andSrt_matchExpectedSchema() {
        val cues = listOf(
            TranscriptCue(1, 1_200L, 2_800L, "Good morning.")
        )
        val json = TranscriptSegmenter.exportYt2TxtJson("en", cues)
        assertTrue(json.contains("\"engine\": \"tinyasr\""))
        assertTrue(json.contains("\"language\": \"en\""))
        assertTrue(json.contains("\"from\": \"00:00:01,200\""))
        assertTrue(json.contains("\"to\": \"00:00:02,800\""))
        assertTrue(json.contains("\"text\": \"Good morning.\""))

        val srt = TranscriptSegmenter.exportSrt(cues)
        assertEquals("1\n00:00:01,200 --> 00:00:02,800\nGood morning.\n", srt)
    }
}
