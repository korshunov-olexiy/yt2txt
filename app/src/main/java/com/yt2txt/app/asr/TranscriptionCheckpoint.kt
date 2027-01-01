package com.yt2txt.app.asr

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Append complete recognition pieces. A word list and its next PCM frame form one record. */
internal class TranscriptionCheckpoint private constructor(
    private val file: File,
    private val totalSamples: Long
) {
    val words = mutableListOf<TinyAsrWord>()
    var nextSample = 0L
        private set
    private var committed = 0

    companion object {
        suspend fun open(file: File, pcm: File, language: String): TranscriptionCheckpoint {
            // Content URIs can be reused for different audio. Identify the actual decoded stream.
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("tinyasr-v1/$language/".toByteArray())
            pcm.inputStream().use { input ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    digest.update(buffer, 0, size)
                }
            }
            val signature = digest.digest()
            val result = TranscriptionCheckpoint(file, pcm.length() / 2)
            RandomAccessFile(file, "rw").use { log ->
                val old = ByteArray(signature.size)
                if (log.length() >= old.size) log.readFully(old)
                if (!old.contentEquals(signature)) {
                    log.setLength(0)
                    log.seek(0)
                    log.write(signature)
                }
                var validEnd = log.filePointer
                while (log.length() - validEnd >= 12) {
                    val sample = log.readLong()
                    val length = log.readInt()
                    if (sample <= result.nextSample || sample > result.totalSamples ||
                        length !in 1..4_194_304 || length > log.length() - log.filePointer
                    ) break
                    val bytes = ByteArray(length)
                    log.readFully(bytes)
                    val batch = runCatching { Json.decodeFromString<List<TinyAsrWord>>(bytes.decodeToString()) }
                        .getOrNull() ?: break
                    result.words.addAll(batch)
                    result.nextSample = sample
                    validEnd = log.filePointer
                }
                if (log.length() != validEnd) log.setLength(validEnd)
            }
            result.committed = result.words.size
            return result
        }
    }

    fun commit(position: Long) {
        val sample = position.coerceAtMost(totalSamples)
        if (sample <= nextSample || committed == words.size) return
        val bytes = Json.encodeToString(words.subList(committed, words.size)).toByteArray()
        RandomAccessFile(file, "rw").use { log ->
            log.seek(log.length())
            log.writeLong(sample)
            log.writeInt(bytes.size)
            log.write(bytes)
            log.fd.sync()
        }
        nextSample = sample
        committed = words.size
    }

    fun clear() {
        file.delete()
    }
}
