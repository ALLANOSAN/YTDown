package com.example.ytdown.core.infrastructure

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.ytdown.core.business.ArquivosDeAudio
import com.example.ytdown.utils.LocalLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject

/**
 * Nomes de arquivo da biblioteca nos tres mundos em que ela mora:
 * documento SAF (`DocumentsContract`), item do MediaStore (exportacao
 * padrao do Android 10+) e caminho comum.
 */
class ArquivosDeAudioAndroid @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : ArquivosDeAudio {

    override fun nomeAtual(caminho: String): String? {
        if (!caminho.startsWith("content://")) {
            return File(caminho).takeIf { it.isFile }?.name
        }
        return try {
            context.contentResolver.query(
                Uri.parse(caminho), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) {
            LocalLogger.debug("Nome ilegivel: $caminho (${e.message})", tag = "ArquivosDeAudio")
            null
        }
    }

    override fun nomesNaPasta(caminho: String): Set<String> {
        if (!caminho.startsWith("content://")) {
            return File(caminho).parentFile?.list()?.toSet().orEmpty()
        }
        val uri = Uri.parse(caminho)
        if (!DocumentsContract.isDocumentUri(context, uri) || !caminho.contains("/tree/")) return emptySet()
        return try {
            // Id de documento do externalstorage: "primary:Music/YTDown/x.m4a".
            val pai = DocumentsContract.getDocumentId(uri).substringBeforeLast('/', "")
            if (pai.isEmpty()) return emptySet()
            val filhos = DocumentsContract.buildChildDocumentsUriUsingTree(uri, pai)
            context.contentResolver.query(
                filhos, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
            )?.use { c ->
                buildSet { while (c.moveToNext()) c.getString(0)?.let { add(it) } }
            }.orEmpty()
        } catch (e: Exception) {
            LocalLogger.debug("Pasta ilistavel: $caminho (${e.message})", tag = "ArquivosDeAudio")
            emptySet()
        }
    }

    override fun renomear(caminho: String, novoNome: String): String? {
        if (!caminho.startsWith("content://")) {
            val origem = File(caminho)
            val destino = File(origem.parentFile, novoNome)
            if (destino.exists()) return null
            return if (origem.renameTo(destino)) destino.absolutePath else null
        }
        val uri = Uri.parse(caminho)
        if (uri.authority == MediaStore.AUTHORITY) {
            // O app e dono do que exportou: o MediaStore aceita trocar o nome.
            val valores = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, novoNome) }
            return if (context.contentResolver.update(uri, valores, null, null) > 0) caminho else null
        }
        return DocumentsContract.renameDocument(context.contentResolver, uri, novoNome)?.toString()
    }
}
