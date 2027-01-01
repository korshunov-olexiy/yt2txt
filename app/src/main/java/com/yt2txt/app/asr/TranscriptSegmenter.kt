package com.yt2txt.app.asr

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

@Serializable
data class TinyAsrWord(
    val text: String,
    val start: Double,
    val end: Double,
    val join: Boolean = false
)

@Serializable
data class TimedWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val join: Boolean = false
)

data class TranscriptCue(
    val segmentId: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<TimedWord> = emptyList()
)

@Serializable
data class Yt2TxtJsonDocument(
    val engine: String = "tinyasr",
    val result: Yt2TxtJsonResult,
    val transcription: List<Yt2TxtJsonItem>
)

@Serializable
data class Yt2TxtJsonResult(
    val language: String
)

@Serializable
data class Yt2TxtJsonItem(
    val text: String,
    val timestamps: Yt2TxtJsonTimestamps
)

@Serializable
data class Yt2TxtJsonTimestamps(
    val from: String,
    val to: String
)

object TranscriptSegmenter {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    const val MAX_SEGMENT_DURATION_MS = 6000L
    const val PAUSE_SPLIT_THRESHOLD_MS = 750L
    const val MAX_SEGMENT_CHARS = 84

    fun parseWordChunkJson(jsonArrayText: String): List<TinyAsrWord> {
        val trimmed = jsonArrayText.trim()
        if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
        return json.decodeFromString<List<TinyAsrWord>>(trimmed)
    }

    /**
     * Converts raw TinyASR words into monotonic, non-overlapping, positive-duration cues
     * with stable 1-based segment IDs and preserved word timestamps.
     *
     * @param words Raw word stream from TinyASR (seconds relative to PCM start).
     * @param durationMs Total PCM duration in milliseconds (without offset).
     * @param initialOffsetMs Optional timeline offset (e.g. audio track start PTS relative to video).
     */
    fun buildSegments(
        words: List<TinyAsrWord>,
        durationMs: Long,
        initialOffsetMs: Long = 0L
    ): List<TranscriptCue> {
        require(durationMs > 0L) { "Тривалість аудіо має бути додатною." }
        val offset = max(0L, initialOffsetMs)
        val effectiveMaxMs = durationMs + offset

        data class MutableCue(
            var startMs: Long,
            var endMs: Long,
            val textBuilder: StringBuilder,
            val words: MutableList<TimedWord>
        )

        val cues = mutableListOf<MutableCue>()
        var lastWordStartMs = 0L

        for (raw in words) {
            val value = raw.text.trim()
            if (value.isEmpty()) continue

            val relStart = (raw.start * 1000.0).roundToLong()
            val relEnd = min(durationMs, (raw.end * 1000.0).roundToLong())
            if (relStart < 0L || relStart > durationMs) {
                throw IllegalArgumentException("Некоректна початкова мітка TinyASR: ${raw.start}")
            }
            val startMs = max(lastWordStartMs, relStart + offset)
            val clampedEndMs = min(effectiveMaxMs, max(startMs, relEnd + offset))
            lastWordStartMs = startMs

            val timedWord = TimedWord(
                text = value,
                startMs = startMs,
                endMs = max(startMs + 1L, clampedEndMs),
                join = raw.join
            )

            if (cues.isNotEmpty()) {
                val prev = cues.last()
                val currentText = prev.textBuilder.toString()
                val shouldSplit = (clampedEndMs - prev.startMs > MAX_SEGMENT_DURATION_MS) ||
                    (startMs - prev.endMs > PAUSE_SPLIT_THRESHOLD_MS) ||
                    (currentText.length + value.length >= MAX_SEGMENT_CHARS) ||
                    currentText.endsWith('.') ||
                    currentText.endsWith('!') ||
                    currentText.endsWith('?')

                if (raw.join || !shouldSplit || startMs < prev.endMs || startMs == clampedEndMs) {
                    if (!raw.join) prev.textBuilder.append(' ')
                    prev.textBuilder.append(value)
                    prev.endMs = max(prev.endMs, max(startMs + 1L, clampedEndMs))
                    prev.words.add(timedWord)
                    continue
                }
            }

            val nextStart = if (cues.isNotEmpty()) max(startMs, cues.last().endMs) else startMs
            val nextEnd = max(nextStart + 1L, clampedEndMs)
            cues.add(
                MutableCue(
                    startMs = nextStart,
                    endMs = nextEnd,
                    textBuilder = StringBuilder(value),
                    words = mutableListOf(timedWord)
                )
            )
        }

        if (cues.isEmpty()) {
            throw IllegalStateException("TinyASR не розпізнав мовлення.")
        }

        return cues.mapIndexed { idx, c ->
            TranscriptCue(
                segmentId = idx + 1,
                startMs = c.startMs,
                endMs = c.endMs,
                text = c.textBuilder.toString(),
                words = c.words.toList()
            )
        }
    }

    fun formatSrtTimestamp(ms: Long): String {
        val safe = max(0L, ms)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1000L
        val millis = safe % 1000L
        return "%02d:%02d:%02d,%03d".format(java.util.Locale.ROOT, hours, minutes, seconds, millis)
    }

    fun formatDisplayTime(ms: Long): String {
        val safe = max(0L, ms)
        val totalSec = safe / 1000L
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0L) {
            "%02d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }

    fun exportTxt(cues: List<TranscriptCue>): String {
        return buildString {
            for (cue in cues) {
                append(cue.text)
                append('\n')
            }
        }
    }

    fun exportSrt(cues: List<TranscriptCue>): String {
        return cues.mapIndexed { index, cue ->
            "${index + 1}\n${formatSrtTimestamp(cue.startMs)} --> ${formatSrtTimestamp(cue.endMs)}\n${cue.text}"
        }.joinToString(separator = "\n\n", postfix = "\n")
    }

    fun exportYt2TxtJson(languageCode: String, cues: List<TranscriptCue>): String {
        val doc = Yt2TxtJsonDocument(
            engine = "tinyasr",
            result = Yt2TxtJsonResult(language = languageCode),
            transcription = cues.map { cue ->
                Yt2TxtJsonItem(
                    text = cue.text,
                    timestamps = Yt2TxtJsonTimestamps(
                        from = formatSrtTimestamp(cue.startMs),
                        to = formatSrtTimestamp(cue.endMs)
                    )
                )
            }
        )
        return json.encodeToString(doc) + "\n"
    }
}
