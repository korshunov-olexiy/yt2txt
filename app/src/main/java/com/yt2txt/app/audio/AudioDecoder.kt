package com.yt2txt.app.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class DecodedAudioInfo(
    val pcmFile: File,
    val sampleRate: Int = 16_000,
    val totalSamples: Long,
    val durationMs: Long,
    val initialAudioOffsetMs: Long
)

class AudioDecodeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Decodes local audio/video files (WAV, MP3, M4A/AAC, MP4, WebM/Opus, etc.)
 * into streaming 16 kHz mono PCM16 LE on disk with bounded memory.
 */
class AudioDecoder(private val context: Context) {

    suspend fun decodeToPcm16k(
        sourceUri: Uri?,
        sourceFile: File?,
        outputPcmFile: File,
        onProgress: (Float?) -> Unit = {}
    ): DecodedAudioInfo = withContext(Dispatchers.IO) {
        require(sourceUri != null || sourceFile != null) { "Не вказано джерело аудіо." }

        // Fast path for standard uncompressed PCM WAV files (also preserves 100% sample accuracy for mic recordings)
        tryDecodeDirectWav(sourceUri, sourceFile, outputPcmFile, onProgress)?.let {
            return@withContext it
        }

        decodeViaMediaCodec(sourceUri, sourceFile, outputPcmFile, onProgress)
    }

    private suspend fun tryDecodeDirectWav(
        sourceUri: Uri?,
        sourceFile: File?,
        outputPcmFile: File,
        onProgress: (Float?) -> Unit
    ): DecodedAudioInfo? {
        val openStream: () -> InputStream? = {
            when {
                sourceFile != null -> FileInputStream(sourceFile)
                sourceUri != null -> context.contentResolver.openInputStream(sourceUri)
                else -> null
            }
        }

        val input = openStream() ?: throw AudioDecodeException("Не вдалося відкрити файл аудіо.")
        return decodeWavStream(input, outputPcmFile, onProgress)
    }

    internal suspend fun decodeWavStream(
        input: InputStream, outputPcmFile: File, onProgress: (Float?) -> Unit = {}
    ): DecodedAudioInfo? {
        input.use { stream ->
            val header = ByteArray(12)
            if (readFully(stream, header, 12) < 12) return null
            if (String(header, 0, 4) != "RIFF" || String(header, 8, 4) != "WAVE") return null

            var audioFormat = -1
            var channels = 0
            var sampleRate = 0
            var bitsPerSample = 0
            var dataSize = -1L

            val chunkHeader = ByteArray(8)
            while (readFully(stream, chunkHeader, 8) == 8) {
                val id = String(chunkHeader, 0, 4)
                val size = ByteBuffer.wrap(chunkHeader, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                when (id) {
                    "fmt " -> {
                        if (size < 16) throw AudioDecodeException("Пошкоджений заголовок WAV.")
                        val fmtBytes = ByteArray(16)
                        if (readFully(stream, fmtBytes, fmtBytes.size) < 16) return null
                        val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                        audioFormat = bb.short.toInt() and 0xFFFF
                        channels = bb.short.toInt() and 0xFFFF
                        sampleRate = bb.int
                        bb.int // byteRate
                        bb.short // blockAlign
                        bitsPerSample = bb.short.toInt() and 0xFFFF
                        val skipRest = size - fmtBytes.size + size % 2
                        if (skipRest > 0) skipFully(stream, skipRest)
                    }
                    "data" -> {
                        dataSize = size
                        break
                    }
                    else -> {
                        skipFully(stream, size + (size % 2))
                    }
                }
            }

            // Only direct-decode uncompressed PCM (1) or IEEE Float (3) with valid metadata
            if ((audioFormat != 1 && audioFormat != 3) || channels <= 0 || sampleRate <= 0 || dataSize <= 0L) {
                return null
            }
            if (audioFormat == 1 && bitsPerSample != 16) return null
            if (audioFormat == 3 && bitsPerSample != 32) return null

            val frameBytes = channels * (bitsPerSample / 8)
            if (frameBytes > 65536 || dataSize % frameBytes != 0L) {
                throw AudioDecodeException("Неповний PCM-кадр WAV.")
            }
            val resampler = StreamingMonoResampler(sampleRate, channels, 16_000)
            var totalOutSamples = 0L
            var bytesReadTotal = 0L
            val readBuf = ByteArray(64 * 1024)
            val byteOutBuf = ByteArray(128 * 1024)

            BufferedOutputStream(FileOutputStream(outputPcmFile), 64 * 1024).use { out ->
                var remaining = dataSize
                while (remaining > 0) {
                    currentCoroutineContext().ensureActive()
                    val maxRead = (readBuf.size / frameBytes) * frameBytes
                    val toRead = minOf(remaining, maxRead.toLong()).toInt()
                    val alignedGot = readFully(stream, readBuf, toRead)
                    if (alignedGot != toRead) throw AudioDecodeException("Неочікуваний кінець WAV-файлу.")
                    remaining -= alignedGot
                    bytesReadTotal += alignedGot

                    if (audioFormat == 1) {
                        val shortCount = alignedGot / 2
                        val shorts = ShortArray(shortCount)
                        ByteBuffer.wrap(readBuf, 0, alignedGot).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
                        resampler.processPcm16Interleaved(shorts, shortCount) { outShorts, count ->
                            writeShortsLe(out, outShorts, count, byteOutBuf)
                            totalOutSamples += count
                        }
                    } else {
                        val floatCount = alignedGot / 4
                        val floats = FloatArray(floatCount)
                        ByteBuffer.wrap(readBuf, 0, alignedGot).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(floats)
                        resampler.processFloatInterleaved(floats, floatCount) { outShorts, count ->
                            writeShortsLe(out, outShorts, count, byteOutBuf)
                            totalOutSamples += count
                        }
                    }

                    if (dataSize > 0) {
                        onProgress((bytesReadTotal.toFloat() / dataSize.toFloat()).coerceIn(0f, 1f))
                    }
                }
                out.flush()
            }

            if (totalOutSamples <= 0L) {
                throw AudioDecodeException("Аудіофайл порожній або пошкоджений.")
            }

            return DecodedAudioInfo(
                pcmFile = outputPcmFile,
                sampleRate = 16_000,
                totalSamples = totalOutSamples,
                durationMs = (totalOutSamples * 1000L) / 16_000L,
                initialAudioOffsetMs = 0L
            )
        }
    }

    private suspend fun decodeViaMediaCodec(
        sourceUri: Uri?,
        sourceFile: File?,
        outputPcmFile: File,
        onProgress: (Float?) -> Unit
    ): DecodedAudioInfo {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (sourceFile != null) {
                extractor.setDataSource(sourceFile.absolutePath)
            } else if (sourceUri != null) {
                extractor.setDataSource(context, sourceUri, null)
            }

            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            var hasVideoTrack = false
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) hasVideoTrack = true
                if (audioTrackIndex < 0 && mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                }
            }

            if (audioTrackIndex < 0 || audioFormat == null) {
                if (hasVideoTrack) {
                    throw AudioDecodeException("У відеофайлі відсутня аудіодоріжка.")
                } else {
                    throw AudioDecodeException("Файл не містить аудіодоріжки або має непідтримуваний формат.")
                }
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = audioFormat.getString(MediaFormat.KEY_MIME)
                ?: throw AudioDecodeException("Невідомий формат аудіодоріжки.")
            val durationUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
                audioFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                -1L
            }

            var currentSampleRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                44_100
            }
            var currentChannels = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }
            var currentPcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            val resampler = StreamingMonoResampler(currentSampleRate, currentChannels, 16_000)
            val bufferInfo = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var firstOutputPtsUs: Long? = null
            var totalOutSamples = 0L
            val byteOutBuf = ByteArray(128 * 1024)

            BufferedOutputStream(FileOutputStream(outputPcmFile), 64 * 1024).use { out ->
                while (!sawOutputEos) {
                    currentCoroutineContext().ensureActive()

                    if (!sawInputEos) {
                        val inIndex = codec.dequeueInputBuffer(10_000L)
                        if (inIndex >= 0) {
                            val inBuf = codec.getInputBuffer(inIndex)
                            if (inBuf != null) {
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(
                                        inIndex,
                                        0,
                                        0,
                                        0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    sawInputEos = true
                                } else {
                                    val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                                    codec.queueInputBuffer(inIndex, 0, sampleSize, ptsUs, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIndex >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIndex)
                            if (outBuf != null && bufferInfo.size > 0) {
                                if (firstOutputPtsUs == null && bufferInfo.presentationTimeUs >= 0L) {
                                    firstOutputPtsUs = bufferInfo.presentationTimeUs
                                }
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)

                                when (currentPcmEncoding) {
                                    AudioFormat.ENCODING_PCM_FLOAT -> {
                                        val floatCount = bufferInfo.size / 4
                                        val floats = FloatArray(floatCount)
                                        slice.asFloatBuffer().get(floats)
                                        resampler.processFloatInterleaved(floats, floatCount) { shorts, count ->
                                            writeShortsLe(out, shorts, count, byteOutBuf)
                                            totalOutSamples += count
                                        }
                                    }
                                    AudioFormat.ENCODING_PCM_8BIT -> {
                                        val bytes = ByteArray(bufferInfo.size)
                                        slice.get(bytes)
                                        val floats = FloatArray(bytes.size) { idx ->
                                            ((bytes[idx].toInt() and 0xFF) - 128) / 128f
                                        }
                                        resampler.processFloatInterleaved(floats, floats.size) { shorts, count ->
                                            writeShortsLe(out, shorts, count, byteOutBuf)
                                            totalOutSamples += count
                                        }
                                    }
                                    else -> {
                                        val shortCount = bufferInfo.size / 2
                                        val shorts = ShortArray(shortCount)
                                        slice.asShortBuffer().get(shorts)
                                        resampler.processPcm16Interleaved(shorts, shortCount) { outShorts, count ->
                                            writeShortsLe(out, outShorts, count, byteOutBuf)
                                            totalOutSamples += count
                                        }
                                    }
                                }

                                if (durationUs > 0L && bufferInfo.presentationTimeUs >= 0L) {
                                    onProgress((bufferInfo.presentationTimeUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f))
                                } else {
                                    onProgress(null)
                                }
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                sawOutputEos = true
                            }
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFmt = codec.outputFormat
                            if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                currentSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                currentChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                            if (newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                currentPcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                            resampler.reconfigure(currentSampleRate, currentChannels)
                        }
                    }
                }
                out.flush()
            }

            if (totalOutSamples <= 0L) {
                throw AudioDecodeException("Не вдалося декодувати жодного аудіосемпла. Файл може бути пошкодженим.")
            }

            val initialOffsetMs = ((firstOutputPtsUs ?: 0L) / 1000L).coerceAtLeast(0L)
            return DecodedAudioInfo(
                pcmFile = outputPcmFile,
                sampleRate = 16_000,
                totalSamples = totalOutSamples,
                durationMs = (totalOutSamples * 1000L) / 16_000L,
                initialAudioOffsetMs = initialOffsetMs
            )
        } catch (ce: CancellationException) {
            outputPcmFile.delete()
            throw ce
        } catch (ade: AudioDecodeException) {
            outputPcmFile.delete()
            throw ade
        } catch (e: Exception) {
            outputPcmFile.delete()
            throw AudioDecodeException("Помилка декодування аудіо: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun writeShortsLe(
        out: BufferedOutputStream,
        shorts: ShortArray,
        count: Int,
        scratch: ByteArray
    ) {
        var idx = 0
        while (idx < count) {
            val batch = minOf(count - idx, scratch.size / 2)
            var b = 0
            for (i in 0 until batch) {
                val v = shorts[idx + i].toInt()
                scratch[b++] = (v and 0xFF).toByte()
                scratch[b++] = ((v ushr 8) and 0xFF).toByte()
            }
            out.write(scratch, 0, b)
            idx += batch
        }
    }

    private fun readFully(stream: InputStream, buf: ByteArray, len: Int): Int {
        var total = 0
        while (total < len) {
            val got = stream.read(buf, total, len - total)
            if (got <= 0) break
            total += got
        }
        return total
    }

    private fun skipFully(stream: InputStream, bytes: Long) {
        var rem = bytes
        while (rem > 0) {
            val skipped = stream.skip(rem)
            if (skipped <= 0) {
                if (stream.read() == -1) break
                rem--
            } else {
                rem -= skipped
            }
        }
    }
}
