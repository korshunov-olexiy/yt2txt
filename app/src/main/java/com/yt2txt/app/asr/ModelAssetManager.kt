package com.yt2txt.app.asr

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class PreparedModels(
    val asrModelFile: File,
    val vadModelFile: File,
    val lidModelFile: File
)

class ModelAssetManager(private val context: Context) {

    data class ModelSpec(
        val assetPath: String,
        val fileName: String,
        val expectedSha256: String
    )

    companion object {
        val ASR_MODEL = ModelSpec(
            assetPath = "models/en-ru-uk.tzf",
            fileName = "en-ru-uk.tzf",
            expectedSha256 = "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"
        )
        val VAD_MODEL = ModelSpec(
            assetPath = "models/silero_vad.onnx",
            fileName = "silero_vad.onnx",
            expectedSha256 = "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"
        )
        val LID_MODEL = ModelSpec(
            assetPath = "models/tinylid.bin",
            fileName = "tinylid.bin",
            expectedSha256 = "fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc"
        )
        val SUPPORTED_LANGUAGES = setOf("uk", "en", "ru")
    }

    private val prepareMutex = Mutex()
    @Volatile
    private var cachedModels: PreparedModels? = null

    suspend fun ensureModelsPrepared(): PreparedModels = prepareMutex.withLock {
        cachedModels?.let { existing ->
            if (existing.asrModelFile.isFile && existing.vadModelFile.isFile && existing.lidModelFile.isFile) {
                return@withLock existing
            }
        }
        withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, "tinyasr_models").apply { mkdirs() }
            val asr = ensureSingleModel(dir, ASR_MODEL)
            val vad = ensureSingleModel(dir, VAD_MODEL)
            val lid = ensureSingleModel(dir, LID_MODEL)
            PreparedModels(asr, vad, lid).also { cachedModels = it }
        }
    }

    private fun ensureSingleModel(dir: File, spec: ModelSpec): File {
        val target = File(dir, spec.fileName)
        val marker = File(dir, "${spec.fileName}.sha256")
        if (target.isFile && marker.isFile && marker.readText().trim() == spec.expectedSha256 && target.length() > 0L) {
            return target
        }

        if (target.isFile && sha256Of(target) == spec.expectedSha256) {
            writeMarkerAtomically(marker, spec.expectedSha256)
            return target
        }

        val tmp = File(dir, "${spec.fileName}.tmp.${System.nanoTime()}")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            context.assets.open(spec.assetPath).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (actualHash != spec.expectedSha256) {
                tmp.delete()
                throw IllegalStateException(
                    "Пошкоджено файл моделі ${spec.fileName}: очікувано ${spec.expectedSha256}, отримано $actualHash"
                )
            }
            if (target.exists() && !target.delete()) {
                throw IllegalStateException("Не вдалося оновити файл моделі ${spec.fileName}")
            }
            if (!tmp.renameTo(target)) {
                throw IllegalStateException("Не вдалося атомарно зберегти модель ${spec.fileName}")
            }
            writeMarkerAtomically(marker, actualHash)
            return target
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private fun writeMarkerAtomically(marker: File, sha256: String) {
        val tmp = File(marker.parentFile, "${marker.name}.tmp.${System.nanoTime()}")
        tmp.writeText(sha256)
        if (marker.exists()) marker.delete()
        tmp.renameTo(marker)
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
