package com.example.ytdown.core.business

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.persistence.DownloadDao
import com.example.ytdown.utils.LocalLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject

/** Cada tipo de endereco de arquivo se apaga de um jeito no Android. */
enum class ComoApagar { DOCUMENTO, MEDIASTORE, ARQUIVO }

/** Apaga o arquivo do celular; true se apagou ou se ja nao existia. */
interface ApagadorDeArquivo {
    suspend fun apagar(caminho: String, como: ComoApagar): Boolean
}

/** Tira a musica do banco do app (as playlists saem junto, por CASCADE). */
interface RegistroDaBiblioteca {
    suspend fun remover(id: String)
}

/**
 * "Excluir" da Biblioteca: apaga do celular e do app. O arquivo sai PRIMEIRO; ao contrario, o
 * "Excluir" antigo deixava o arquivo quando falhava, e ele voltava na proxima varredura.
 */
class ExclusaoDeMusica @Inject constructor(
    private val apagador: ApagadorDeArquivo,
    private val registro: RegistroDaBiblioteca,
) {
    enum class Resultado { EXCLUIDA, FALHOU }

    suspend fun excluir(musica: DownloadItemEntity): Resultado {
        val alvo = alvo(musica)
        if (alvo != null && !apagador.apagar(alvo.first, alvo.second)) return Resultado.FALHOU
        registro.remover(musica.id)
        return Resultado.EXCLUIDA
    }

    companion object {
        /**
         * O arquivo da musica e como apaga-lo. O exportado vence; o outputPath so conta se for arquivo
         * de audio — no download ele guarda a PASTA de destino, que nunca pode ser apagada.
         */
        fun alvo(musica: DownloadItemEntity): Pair<String, ComoApagar>? {
            val exportado = musica.exportedPath?.takeIf { it.isNotBlank() }
            val caminho = exportado ?: musica.outputPath.takeIf { it.isNotBlank() } ?: return null
            return when {
                caminho.startsWith("content://media/") -> caminho to ComoApagar.MEDIASTORE
                caminho.startsWith("content://") -> caminho to ComoApagar.DOCUMENTO
                exportado != null || File(caminho).extension.isNotEmpty() -> caminho to ComoApagar.ARQUIVO
                else -> null
            }
        }
    }
}

class ApagadorDeArquivoAndroid @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : ApagadorDeArquivo {

    override suspend fun apagar(caminho: String, como: ComoApagar): Boolean = withContext(Dispatchers.IO) {
        try {
            when (como) {
                // Pasta escolhida pelo seletor do Android: contentResolver.delete nao
                // apaga documento SAF, so o DocumentsContract.
                ComoApagar.DOCUMENTO -> DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(caminho))
                ComoApagar.MEDIASTORE ->
                    Uri.parse(caminho).let { context.contentResolver.delete(it, null, null) > 0 || !existe(it) }
                ComoApagar.ARQUIVO -> File(caminho).let { !it.exists() || it.delete() }
            }
        } catch (e: FileNotFoundException) {
            true // ja nao existia
        } catch (e: Exception) {
            LocalLogger.error("Nao consegui apagar o arquivo da musica", e, "ExclusaoDeMusica")
            false
        }
    }

    private fun existe(uri: Uri): Boolean =
        context.contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns._ID), null, null, null)
            ?.use { it.moveToFirst() } ?: false
}

class RegistroDaBibliotecaRoom @Inject constructor(
    private val dao: DownloadDao,
) : RegistroDaBiblioteca {
    override suspend fun remover(id: String) {
        dao.getById(id)?.let { dao.delete(it) }
    }
}
