package com.yt2txt.app.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    private val permissions = Mutex()
    private val draftReferences = mutableMapOf<String, Int>()

    fun checkpointFile(id: String) = File(tempWorkDir(), "checkpoint_$id.bin")

    // The caller owns the IO dispatcher and must discard a stale result.
    suspend fun prepareLocalUri(uri: Uri): ImportedMediaSource {
        currentCoroutineContext().ensureActive()
        val name = queryDisplayName(uri) ?: "Медіафайл"
        val hasPersisted = permissions.withLock {
            tryTakePersistableReadPermission(uri).also { taken ->
                if (taken) draftReferences[uri.toString()] = (draftReferences[uri.toString()] ?: 0) + 1
            }
        }
        return if (hasPersisted) {
            ImportedMediaSource(
                displayName = name,
                persistedUri = uri.toString(),
                localCopyPath = null,
                copiedReason = null
            )
        } else {
            val ext = name.substringAfterLast('.', "").takeIf {
                it.length in 1..5 && it.all(Char::isLetterOrDigit)
            } ?: "media"
            val dest = File(privateMediaDir(), "import_${UUID.randomUUID()}.$ext")
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(dest).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                        }
                        out.fd.sync()
                    }
                } ?: throw IllegalStateException("Не вдалося прочитати вибраний файл.")
                currentCoroutineContext().ensureActive()
            } catch (e: Exception) {
                dest.delete()
                throw e
            }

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

    suspend fun releaseIfUnused(uri: String, finishDraft: Boolean, isSaved: suspend () -> Boolean) {
        permissions.withLock {
            val count = (draftReferences[uri] ?: 0) - if (finishDraft) 1 else 0
            if (count > 0) draftReferences[uri] = count else draftReferences.remove(uri)
            if (count <= 0 && !isSaved()) {
                try {
                    context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {
                    // Already revoked by the provider.
                }
            }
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
        if (localMediaPath.isNullOrBlank()) return true
        val file = File(localMediaPath)
        // Safety guard: never delete anything outside app-private storage!
        val canonicalMedia = privateMediaDir().canonicalPath
        val canonicalTarget = try {
            file.canonicalPath
        } catch (_: Exception) {
            return false
        }
        if (!canonicalTarget.startsWith(canonicalMedia + File.separator)) return false
        return !file.exists() || (file.isFile && file.delete())
    }

    suspend fun writeUtf8ToUri(uri: Uri, content: String) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.flush()
        } ?: throw IllegalStateException("Не вдалося зберегти файл у вибране місце.")
    }

    /**
     * Copies a downloaded video/audio file into the device's standard Downloads directory.
     * Uses MediaStore.Downloads on Android 10+ (API 29+) without needing legacy storage permissions.
     */
    suspend fun saveMediaToPublicDownloads(
        sourceFile: File,
        title: String,
        mimeType: String?
    ): String = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (!sourceFile.isFile || sourceFile.length() <= 0L) {
            throw IllegalStateException("Завантажений медіафайл відсутній.")
        }

        val extFromFile = sourceFile.extension.lowercase()
            .takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) && it != "media" }
        val ext = extFromFile ?: extensionFromMime(mimeType) ?: "mp4"
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() } ?: mimeFromExtension(ext)

        val cleanBase = title
            .substringBeforeLast(".$ext", title)
            .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(80)
            .trimEnd('.', ' ')
            .ifBlank { "yt2txt_${System.currentTimeMillis()}" }
        val displayName = "$cleanBase.$ext"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Не вдалося створити файл у каталозі «Завантаження».")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    sourceFile.inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                        }
                    }
                    out.flush()
                } ?: throw IllegalStateException("Не вдалося записати файл у «Завантаження».")

                currentCoroutineContext().ensureActive()
                val done = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
                displayName
            } catch (e: Exception) {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Exception) {
                }
                if (e is CancellationException) throw e
                throw IllegalStateException("Не вдалося зберегти у «Завантаження»: ${e.message ?: e.javaClass.simpleName}", e)
            }
        } else {
            @Suppress("DEPRECATION")
            val publicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = if (publicDir != null && (publicDir.exists() || publicDir.mkdirs()) && publicDir.canWrite()) {
                publicDir
            } else {
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: throw IllegalStateException("Каталог «Завантаження» недоступний.")
            }
            targetDir.mkdirs()
            val outFile = uniqueFileInDir(targetDir, cleanBase, ext)
            try {
                sourceFile.inputStream().use { input ->
                    FileOutputStream(outFile).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                        }
                        out.flush()
                    }
                }
                outFile.name
            } catch (e: Exception) {
                outFile.delete()
                if (e is CancellationException) throw e
                throw IllegalStateException("Не вдалося зберегти у «Завантаження»: ${e.message ?: e.javaClass.simpleName}", e)
            }
        }
    }

    private fun uniqueFileInDir(dir: File, base: String, ext: String): File {
        var candidate = File(dir, "$base.$ext")
        var idx = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($idx).$ext")
            idx++
        }
        return candidate
    }

    private fun extensionFromMime(mime: String?): String? = when (mime?.lowercase()?.substringBefore(';')?.trim()) {
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/x-matroska" -> "mkv"
        "video/quicktime" -> "mov"
        "audio/mp4", "audio/aac", "audio/x-m4a" -> "m4a"
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/ogg", "audio/opus" -> "ogg"
        "audio/webm" -> "webm"
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/flac" -> "flac"
        else -> null
    }

    private fun mimeFromExtension(ext: String): String = when (ext.lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        else -> "application/octet-stream"
    }
}
