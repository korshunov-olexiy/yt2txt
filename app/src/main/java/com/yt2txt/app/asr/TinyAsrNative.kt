package com.yt2txt.app.asr

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface TinyAsrCancelCallback {
    fun isCancelled(): Boolean
}

interface TinyAsrTranscribeCallback : TinyAsrCancelCallback {
    fun onWordsJson(wordsJsonArray: String)
    fun onProgress(decodedSec: Float, totalSec: Float)
}

sealed class LanguageDetectResult {
    data class Detected(val languageCode: String, val probability: Float) : LanguageDetectResult()
    data object NoSpeech : LanguageDetectResult()
    data object Cancelled : LanguageDetectResult()
    data class Error(val message: String) : LanguageDetectResult()
}

sealed class TranscribeNativeResult {
    data object Success : TranscribeNativeResult()
    data object Cancelled : TranscribeNativeResult()
    data class Error(val message: String) : TranscribeNativeResult()
}

object TinyAsrNative {
    private val nativeMutex = Mutex()
    @Volatile
    private var loaded: Boolean = false
    @Volatile
    private var loadError: Throwable? = null

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                System.loadLibrary("yt2txt_tinyasr")
                loaded = true
            } catch (t: Throwable) {
                loadError = t
                throw IllegalStateException("Не вдалося завантажити нативну бібліотеку TinyASR: ${t.message}", t)
            }
        }
    }

    fun isAvailable(): Boolean {
        return try {
            ensureLoaded()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun version(): Int {
        ensureLoaded()
        return nativeVersion()
    }

    suspend fun detectLanguage(
        lidModelPath: String,
        vadModelPath: String,
        pcmPath: String,
        threads: Int = 0,
        cancelCallback: TinyAsrCancelCallback
    ): LanguageDetectResult = nativeMutex.withLock {
        ensureLoaded()
        val raw = nativeDetectLanguage(lidModelPath, vadModelPath, pcmPath, threads, cancelCallback)
        when {
            raw == "NO_SPEECH" -> LanguageDetectResult.NoSpeech
            raw == "CANCELLED" -> LanguageDetectResult.Cancelled
            raw.startsWith("OK:") -> {
                val parts = raw.removePrefix("OK:").split(":")
                val code = parts.getOrNull(0)?.trim().orEmpty().lowercase()
                val prob = parts.getOrNull(1)?.toFloatOrNull() ?: 0f
                if (code.isBlank() || code == "nospeech") {
                    LanguageDetectResult.NoSpeech
                } else {
                    LanguageDetectResult.Detected(code, prob)
                }
            }
            else -> LanguageDetectResult.Error(raw.removePrefix("ERR:"))
        }
    }

    suspend fun transcribeFile(
        asrModelPath: String,
        vadModelPath: String,
        pcmPath: String,
        languageCode: String,
        startSample: Long = 0L,
        beam: Int = 4,
        threads: Int = 0,
        callback: TinyAsrTranscribeCallback
    ): TranscribeNativeResult = nativeMutex.withLock {
        ensureLoaded()
        val raw = nativeTranscribeFile(
            asrModelPath,
            vadModelPath,
            pcmPath,
            languageCode,
            beam,
            threads,
            startSample,
            callback
        )
        when {
            raw == "OK" -> TranscribeNativeResult.Success
            raw == "CANCELLED" -> TranscribeNativeResult.Cancelled
            else -> TranscribeNativeResult.Error(raw.removePrefix("ERR:"))
        }
    }

    @JvmStatic
    private external fun nativeVersion(): Int

    @JvmStatic
    private external fun nativeDetectLanguage(
        lidModelPath: String,
        vadModelPath: String,
        pcmPath: String,
        requestedThreads: Int,
        callback: TinyAsrCancelCallback?
    ): String

    @JvmStatic
    private external fun nativeTranscribeFile(
        asrModelPath: String,
        vadModelPath: String,
        pcmPath: String,
        lang: String,
        beam: Int,
        requestedThreads: Int,
        startSample: Long,
        callback: TinyAsrTranscribeCallback?
    ): String
}
