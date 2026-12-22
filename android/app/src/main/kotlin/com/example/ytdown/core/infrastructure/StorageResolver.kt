package com.example.ytdown.core.infrastructure

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.example.ytdown.utils.LocalLogger
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StorageResolver @Inject constructor(private val context: Context) {

    fun nativeLibraryDir(): File = File(context.applicationInfo.nativeLibraryDir)

    fun privateDownloadsDir(isAudio: Boolean): File =
        File(context.filesDir, "YTDown/${if (isAudio) "Audios" else "Videos"}").apply { if (!exists()) mkdirs() }

    // MIME pela extensão real: com "audio/mpeg" fixo, m4a/flac/opus ficavam inacessíveis ou "corrompidos" na galeria.
    private fun resolveMimeType(format: String, isAudio: Boolean): String = when (format.lowercase().trimStart('.')) {
        "m4a", "aac" -> "audio/mp4"
        "flac" -> "audio/flac"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "mp3" -> "audio/mpeg"
        "mp4" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> if (isAudio) "audio/webm" else "video/webm"
        "avi" -> "video/x-msvideo"
        else -> if (isAudio) "audio/mpeg" else "video/mp4"
    }

    /** Exporta para a coleção pública. [format] = extensão (ex.: "m4a"), define o MIME no MediaStore. */
    fun exportToPublicCollection(
        sourceFile: File,
        isAudio: Boolean,
        displayName: String,
        format: String = ""
    ): Uri? {
        if (!sourceFile.exists()) return null

        val resolvedFormat = format.ifBlank { sourceFile.extension.ifBlank { if (isAudio) "mp3" else "mp4" } }
        val resolver = context.contentResolver
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, resolveMimeType(resolvedFormat, isAudio))
            val pasta = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$pasta/YTDown")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (isAudio) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val uri = resolver.insert(collection, contentValues) ?: return null

        return try {
            resolver.openOutputStream(uri, "wt")?.use { output ->
                sourceFile.inputStream().use { it.copyTo(output) }
            }
            contentValues.clear()
            contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, contentValues, null, null)
            uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }

    /** Apaga o arquivo da coleção pública do MediaStore. */
    fun deleteFromPublicCollection(uriString: String?) {
        if (uriString == null) return
        try {
            context.contentResolver.delete(Uri.parse(uriString), null, null)
        } catch (e: Exception) {
            LocalLogger.error("Falha ao deletar arquivo público: $uriString", e, "StorageResolver")
        }
    }
}
