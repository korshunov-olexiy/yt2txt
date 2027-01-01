package com.yt2txt.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class ResamplerAndWavTest {

    @Test
    fun resampler_48kStereoTo16kMono_maintainsExactDurationAcrossChunks() {
        val resampler = StreamingMonoResampler(inputSampleRate = 48_000, channelCount = 2, targetSampleRate = 16_000)
        var totalOut = 0
        // Feed 1 second of 48kHz stereo in 10 chunks of 4800 stereo frames (9600 samples each)
        val chunk = ShortArray(4800 * 2) { 1000 }
        repeat(10) {
            resampler.processPcm16Interleaved(chunk, chunk.size) { _, count ->
                totalOut += count
            }
        }
        // Expected ~16000 samples (within 2 samples boundary tolerance)
        assertTrue("Expected ~16000 samples, got $totalOut", abs(totalOut - 16_000) <= 2)
    }

    @Test
    fun wavFileWriter_writesValidHeaderAndExactDuration() {
        val tmp = File.createTempFile("yt2txt_test_", ".wav")
        try {
            val writer = WavFileWriter(tmp, sampleRate = 16_000, channels = 1, bitsPerSample = 16)
            val halfSec = ShortArray(8000) { 1234 }
            writer.writePcm16(halfSec, halfSec.size)
            // Simulate pause (nothing written) then resume with another 0.5s
            writer.writePcm16(halfSec, halfSec.size)
            val durationMs = writer.finish()

            assertEquals(1000L, durationMs)
            assertEquals(44L + 16_000L * 2L, tmp.length())
            val bytes = tmp.readBytes()
            assertEquals("RIFF", String(bytes, 0, 4))
            assertEquals("WAVE", String(bytes, 8, 4))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun filtersTwelveKhzBeforeDecimation() {
        fun power(hz: Double): Double {
            val resampler = StreamingMonoResampler(48000, 1)
            val tone = ShortArray(48000) {
                (26000 * kotlin.math.sin(2.0 * Math.PI * hz * it / 48000)).toInt().toShort()
            }
            var energy = 0.0
            for (start in tone.indices step 511) {
                val chunk = tone.copyOfRange(start, minOf(start + 511, tone.size))
                resampler.processPcm16Interleaved(chunk, chunk.size) { out, count ->
                    for (i in 0 until count) energy += out[i].toDouble() * out[i]
                }
            }
            return energy
        }
        org.junit.Assert.assertTrue(power(12000.0) < 0.005 * power(4000.0))
    }
}
