package com.yt2txt.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class ImportedMediaSource(
    val displayName: String,
    val persistedUri: String?,
    val localCopyPath: String?,
    val copiedReason: String?
)

class MediaSourceManager(private val context: Context) {

    fun privateMediaDir(): File = File(context.filesDir, "media").apply { mkdirs() }
    fun tempWorkDir(): File = File(context.cacheDir, "yt2txt_work").apply { mkdirs() }

    fun newRecordingFile(): File {
        val name = "voice_${System.currentTimeMillis()}.wav"
        return File(privateMediaDir(), name)
    }

    fun newTaskWorkDir(taskId: String): File {
        return File(tempWorkDir(), "task_$taskId").apply { mkdirs() }
    }

    fun cleanupTaskWorkDir(taskId: String) {
        File(tempWorkDir(), "task_$taskId").deleteRecursively()
    }

    fun cleanupStaleTempDirs() {
        tempWorkDir().listFiles()?.forEach { it.deleteRecursively() }
    }

    suspend fun prepareLocalUri(uri: Uri): ImportedMediaSource = withContext(Dispatchers.IO) {
        val name = queryDisplayName(uri) ?: "Медіафайл"
        val hasPersisted = tryTakePersistableReadPermission(uri)
        if (hasPersisted) {
            ImportedMediaSource(
                displayName = name,
                persistedUri = uri.toString(),
                localCopyPath = null,
                copiedReason = null
            )
        } else {
            val ext = name.substringAfterLast('.', "").takeIf { it.length in 1..5 } ?: "media"
            val dest = File(privateMediaDir(), "import_${System.currentTimeMillis()}.$ext")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                    out.fd.sync()
                }
            } ?: throw IllegalStateException("Не вдалося прочитати вибраний файл.")

            ImportedMediaSource(
                displayName = name,
                persistedUri = null,
                localCopyPath = dest.absolutePath,
                copiedReason = "Створено приватну копію медіа для надійної обробки та прослуховування. Її можна видалити окремо від тексту."
            )
        }
    }

    fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.takeIf { it.isNotBlank() }
                } else null
            }
        } catch (_: Exception) {
            uri.lastPathSegment?.substringAfterLast('/')
        }
    }

    private fun tryTakePersistableReadPermission(uri: Uri): Boolean {
        return try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isPlayableSourceAvailable(localMediaPath: String?, persistedUri: String?): Boolean {
        if (!localMediaPath.isNullOrBlank()) {
            return File(localMediaPath).isFile
        }
        if (!persistedUri.isNullOrBlank()) {
            return try {
                val uri = Uri.parse(persistedUri)
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            } catch (_: Exception) {
                false
            }
        }
        return false
    }

    fun deletePrivateCopy(localMediaPath: String?): Boolean {
        if (localMediaPath.isNullOrBlank()) return false
        val file = File(localMediaPath)
        // Safety guard: never delete anything outside app-private storage!
        val canonicalMedia = privateMediaDir().canonicalPath
        val canonicalTarget = try {
            file.canonicalPath
        } catch (_: Exception) {
            return false
        }
        if (!canonicalTarget.startsWith(canonicalMedia)) return false
        return file.delete()
    }

    suspend fun writeUtf8ToUri(uri: Uri, content: String) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.flush()
        } ?: throw IllegalStateException("Не вдалося зберегти файл у вибране місце.")
    }
}
