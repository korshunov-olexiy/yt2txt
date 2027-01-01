package com.yt2txt.app.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Streams 16 kHz mono signed PCM16 LE samples directly into a valid RIFF/WAVE file,
 * updating the header size fields cleanly on finish.
 */
class WavFileWriter(
    private val file: File,
    private val sampleRate: Int = 16_000,
    private val channels: Int = 1,
    private val bitsPerSample: Int = 16
) {
    private val raf = RandomAccessFile(file, "rw")
    private var dataBytesWritten: Long = 0L
    private var closed: Boolean = false

    init {
        raf.setLength(0L)
        writeHeader(0L)
    }

    fun writePcm16(samples: ShortArray, count: Int) {
        if (closed || count <= 0) return
        val bytes = ByteArray(count * 2)
        var b = 0
        for (i in 0 until count) {
            val v = samples[i].toInt()
            bytes[b++] = (v and 0xFF).toByte()
            bytes[b++] = ((v ushr 8) and 0xFF).toByte()
        }
        raf.write(bytes)
        dataBytesWritten += bytes.size
    }

    fun totalDurationMs(): Long {
        val bytesPerSecond = sampleRate.toLong() * channels * (bitsPerSample / 8)
        return if (bytesPerSecond > 0L) (dataBytesWritten * 1000L) / bytesPerSecond else 0L
    }

    fun finish(): Long {
        if (!closed) {
            closed = true
            try {
                writeHeader(dataBytesWritten)
                raf.fd.sync()
            } finally {
                raf.close()
            }
        }
        return totalDurationMs()
    }

    fun abortAndDelete() {
        if (!closed) {
            closed = true
            try {
                raf.close()
            } catch (_: Exception) {
            }
        }
        file.delete()
    }

    private fun writeHeader(dataSize: Long) {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = (channels * (bitsPerSample / 8)).toShort()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt((36L + dataSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // PCM chunk size
        header.putShort(1) // PCM format
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign)
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        raf.seek(0L)
        raf.write(header.array())
    }
}
