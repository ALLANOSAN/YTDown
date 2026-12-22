package com.example.ytdown.services

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.example.ytdown.core.domain.StorageMediaType
import com.example.ytdown.core.domain.StorageMimeType
import com.example.ytdown.core.domain.StoragePath
import com.example.ytdown.utils.FileNameSanitizer
import com.example.ytdown.utils.LocalLogger
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.io.File
import java.io.IOException

private data class ExportTarget(val collection: Uri, val relativePath: String, val strategy: String)

/** Exporta arquivos para as coleções públicas (MediaStore), com o seletor do SAF como último recurso. */
class StorageService @javax.inject.Inject constructor() {

    companion object {
        private const val TAG = "StorageService"

        /** Pedido para a UI abrir o seletor do SAF (ActivityResultContracts.CreateDocument). */
        data class SafPickerRequest(
            val mimeType: String,
            val displayName: String,
            val sourcePath: StoragePath,
        )

        val safPickerRequests = MutableSharedFlow<SafPickerRequest>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )

        @Volatile
        private var instance: StorageService? = null

        fun getInstance(): StorageService =
            instance ?: synchronized(this) { instance ?: StorageService().also { instance = it } }
    }

    /** Arquivo de origem esperando o usuário escolher o destino no SAF. */
    private var pendingSafExport: StoragePath? = null

    fun exportToPublicCollection(
        context: Context,
        sourcePath: StoragePath,
        displayName: String,
        mediaType: StorageMediaType,
        mimeType: StorageMimeType,
        allowUserInteractionFallback: Boolean,
    ): Uri? {
        try {
            val sourceFile = sourcePath.toFile().takeIf { it.exists() } ?: return null
            // displayName vem cru do YouTube: sem sanitizar, "../../DCIM/x" escaparia da pasta de destino.
            val fileName = FileNameSanitizer.safeFileName(displayName)
                .ifBlank { FileNameSanitizer.safeFileName(sourceFile.name) }
                .ifBlank { "ytdown_${System.currentTimeMillis()}" }

            val strategyErrors = mutableListOf<String>()
            for (target in buildExportTargets(mediaType)) {
                try {
                    return exportToMediaStore(context, sourceFile, fileName, mimeType.value, target)
                } catch (e: Exception) {
                    strategyErrors.add("${target.strategy}:${e.message ?: "erro desconhecido"}")
                }
            }

            if (allowUserInteractionFallback) {
                launchSafFallback(sourcePath, fileName, mimeType)
                return null
            }
            throw IOException("Falha em todas as estratégias de exportação: ${strategyErrors.joinToString(" | ")}")
        } catch (e: Exception) {
            LocalLogger.error("Erro ao exportar arquivo: ${e.message}", e)
        }
        return null
    }

    suspend fun syncEditedExportedFile(context: Context, sourcePath: String, exportedPath: String): Boolean = try {
        val sourceFile = File(sourcePath)
        if (!sourceFile.exists()) {
            LocalLogger.error("Source file not found: $sourcePath", tag = TAG)
            false
        } else {
            if (exportedPath.startsWith("content://")) {
                val targetUri = Uri.parse(exportedPath)
                copyTo(context, sourceFile, targetUri) ?: throw IOException("Falha ao abrir stream de saída para URI exportada")
                context.contentResolver.notifyChange(targetUri, null)
            } else {
                val targetFile = File(exportedPath)
                targetFile.parentFile?.takeIf { !it.exists() }?.mkdirs()
                sourceFile.copyTo(targetFile, overwrite = true)
            }
            LocalLogger.debug("Sync successful: $sourcePath -> $exportedPath", tag = TAG)
            true
        }
    } catch (e: Exception) {
        LocalLogger.error("Sync failed: ${e.message}", e, TAG)
        false
    }

    private fun buildExportTargets(mediaType: StorageMediaType): List<ExportTarget> {
        val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val downloadsPath = "${Environment.DIRECTORY_DOWNLOADS}/YTDown"
        val principal = when {
            mediaType.isAudio() -> ExportTarget(
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                "${Environment.DIRECTORY_MUSIC}/YTDown",
                "mediastore_audio",
            )
            mediaType.isVideo() -> ExportTarget(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                "${Environment.DIRECTORY_MOVIES}/YTDown",
                "mediastore_video",
            )
            else -> return listOf(ExportTarget(downloads, downloadsPath, "mediastore_downloads"))
        }
        return listOf(principal, ExportTarget(downloads, downloadsPath, "mediastore_downloads_fallback"))
    }

    /** Copia para o alvo: sobrescreve o item de mesmo nome se já existe, senão cria um pendente e publica. */
    private fun exportToMediaStore(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String,
        target: ExportTarget,
    ): Uri {
        val resolver = context.contentResolver
        val publicado = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }

        findExistingInMediaStore(context, target.collection, fileName, target.relativePath)?.let { existingUri ->
            LocalLogger.info("Duplicata detectada no MediaStore, sobrescrevendo: $fileName")
            copyTo(context, sourceFile, existingUri) ?: throw IOException("Falha ao abrir stream para sobrescrita")
            resolver.update(existingUri, publicado, null, null)
            return existingUri
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, target.relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(target.collection, values) ?: throw IOException("Falha ao criar item no MediaStore")
        try {
            copyTo(context, sourceFile, uri) ?: throw IOException("Falha ao abrir stream de saída")
            resolver.update(uri, publicado, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun findExistingInMediaStore(context: Context, collection: Uri, fileName: String, relativePath: String): Uri? {
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
        return context.contentResolver.query(
            collection, arrayOf(MediaStore.MediaColumns._ID), selection, arrayOf(fileName, "$relativePath/"), null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
            Uri.withAppendedPath(collection, id.toString())
        }
    }

    /** Copia o arquivo para a URI; null quando o stream de saída não abre. */
    private fun copyTo(context: Context, sourceFile: File, uri: Uri): Long? =
        context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
            sourceFile.inputStream().use { it.copyTo(output) }
        }

    // Emite em safPickerRequests (em vez do startActivityForResult deprecated): a UI reage
    // com ActivityResultContracts.CreateDocument.
    private fun launchSafFallback(sourcePath: StoragePath, displayName: String, mimeType: StorageMimeType) {
        pendingSafExport = sourcePath
        safPickerRequests.tryEmit(SafPickerRequest(mimeType.value, displayName, sourcePath))
    }

    /** Chamado pela UI após o usuário escolher o destino no SAF picker. */
    fun completeSafExport(context: Context, uri: Uri) {
        val pending = pendingSafExport ?: return
        pendingSafExport = null
        try {
            val sourceFile = File(pending.value)
            if (sourceFile.exists()) copyTo(context, sourceFile, uri)
        } catch (e: Exception) {
            LocalLogger.error("Erro ao completar SAF export: ${e.message}", e)
        }
    }
}
