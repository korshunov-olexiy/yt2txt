package com.yt2txt.app.audio

import kotlin.math.roundToInt

/**
 * Streaming audio downmixer & resampler to 16 kHz mono signed PCM16 LE.
 * Maintains fractional phase and boundary sample across arbitrary input chunks
 * so multi-minute or multi-hour files convert with zero drift and O(1) memory.
 */
class StreamingMonoResampler(
    private var inputSampleRate: Int,
    private var channelCount: Int,
    private val targetSampleRate: Int = 16_000
) {
    private var phase: Double = 0.0
    private var hasPrevSample: Boolean = false
    private var prevSample: Float = 0f

    private var lowPass = lowPassFilter()

    // Sixth-order Butterworth, with state preserved between PCM buffers.
    private fun lowPassFilter(): List<Biquad> {
        if (inputSampleRate <= targetSampleRate) return emptyList()
        val omega = 2.0 * Math.PI * (0.415 * targetSampleRate) / inputSampleRate
        return List(3) { i -> Biquad(omega, kotlin.math.sin((2 * i + 1) * Math.PI / 12)) }
    }

    private class Biquad(omega: Double, damping: Double) {
        private val cos = kotlin.math.cos(omega)
        private val alpha = kotlin.math.sin(omega) * damping
        private val b = (1 - cos) / (2 * (1 + alpha))
        private val a1 = -2 * cos / (1 + alpha)
        private val a2 = (1 - alpha) / (1 + alpha)
        private var z1 = 0.0
        private var z2 = 0.0

        fun apply(samples: FloatArray) {
            for (i in samples.indices) {
                val x = samples[i] * b
                val y = x + z1
                z1 = 2 * x - a1 * y + z2
                z2 = x - a2 * y
                samples[i] = y.toFloat()
            }
        }
    }

    fun reconfigure(newSampleRate: Int, newChannelCount: Int) {
        if (newSampleRate > 0 && newChannelCount > 0) {
            if (newSampleRate == inputSampleRate && newChannelCount == channelCount) return
            phase = 0.0
            hasPrevSample = false
            inputSampleRate = newSampleRate
            lowPass = lowPassFilter()
            channelCount = newChannelCount
        }
    }

    /**
     * Converts interleaved normalized mono/multi-channel float frames in [-1, 1]
     * and appends resampled 16 kHz PCM16 LE bytes to [onOutput].
     */
    fun processFloatInterleaved(
        interleaved: FloatArray,
        sampleCount: Int,
        onOutput: (ShortArray, Int) -> Unit
    ) {
        if (sampleCount <= 0 || channelCount <= 0 || inputSampleRate <= 0) return
        val frameCount = sampleCount / channelCount
        if (frameCount <= 0) return

        val mono = FloatArray(frameCount)
        if (channelCount == 1) {
            System.arraycopy(interleaved, 0, mono, 0, frameCount)
        } else {
            val invCh = 1f / channelCount.toFloat()
            var idx = 0
            for (f in 0 until frameCount) {
                var sum = 0f
                for (c in 0 until channelCount) {
                    sum += interleaved[idx++]
                }
                mono[f] = sum * invCh
            }
        }
        processMonoFloats(mono, frameCount, onOutput)
    }

    fun processPcm16Interleaved(
        interleaved: ShortArray,
        sampleCount: Int,
        onOutput: (ShortArray, Int) -> Unit
    ) {
        if (sampleCount <= 0 || channelCount <= 0 || inputSampleRate <= 0) return
        val frameCount = sampleCount / channelCount
        if (frameCount <= 0) return

        if (channelCount == 1 && inputSampleRate == targetSampleRate) {
            onOutput(interleaved, frameCount)
            hasPrevSample = true
            prevSample = interleaved[frameCount - 1] / 32768f
            return
        }

        val mono = FloatArray(frameCount)
        val scale = 1f / (32768f * channelCount.toFloat())
        var idx = 0
        for (f in 0 until frameCount) {
            var sum = 0f
            for (c in 0 until channelCount) {
                sum += interleaved[idx++].toFloat()
            }
            mono[f] = sum * scale
        }
        processMonoFloats(mono, frameCount, onOutput)
    }

    private fun processMonoFloats(
        mono: FloatArray,
        frameCount: Int,
        onOutput: (ShortArray, Int) -> Unit
    ) {
        if (inputSampleRate == targetSampleRate) {
            val out = ShortArray(frameCount)
            for (i in 0 until frameCount) {
                out[i] = floatToPcm16(mono[i])
            }
            hasPrevSample = true
            prevSample = mono[frameCount - 1]
            onOutput(out, frameCount)
            return
        }

        for (filter in lowPass) filter.apply(mono)
        val step = inputSampleRate.toDouble() / targetSampleRate.toDouble()
        val estimatedOut = ((frameCount.toDouble() / step) + 4.0).toInt().coerceAtLeast(16)
        val out = ShortArray(estimatedOut)
        var outCount = 0

        // When phase < 0, interpolate between prevSample (at index -1) and mono[0] (at index 0)
        while (phase < frameCount.toDouble() - 1.0) {
            val sample = if (phase < 0.0) {
                val frac = (phase + 1.0).toFloat()
                val s0 = if (hasPrevSample) prevSample else mono[0]
                s0 + (mono[0] - s0) * frac
            } else {
                val i0 = phase.toInt()
                val frac = (phase - i0).toFloat()
                val s0 = mono[i0]
                val s1 = mono[i0 + 1]
                s0 + (s1 - s0) * frac
            }
            if (outCount < out.size) {
                out[outCount++] = floatToPcm16(sample)
            }
            phase += step
        }

        // Shift phase relative to the next chunk so prevSample sits at index -1
        phase -= frameCount.toDouble()
        prevSample = mono[frameCount - 1]
        hasPrevSample = true

        if (outCount > 0) {
            onOutput(out, outCount)
        }
    }

    private fun floatToPcm16(v: Float): Short {
        val clamped = v.coerceIn(-1f, 1f)
        val scaled = (clamped * 32767f).roundToInt().coerceIn(-32768, 32767)
        return scaled.toShort()
    }
}
