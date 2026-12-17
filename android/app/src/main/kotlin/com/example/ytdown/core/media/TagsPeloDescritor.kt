package com.example.ytdown.core.media

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import com.example.ytdown.core.artwork.PythonMetadataBridge
import com.example.ytdown.utils.LocalLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tags de arquivo SAF pelo descritor, sem copiar o arquivo para o cache.
 *
 * Devolve null quando o arquivo nao vai por aqui (ver [AcessoAoAudio]) ou
 * quando o descritor falhou: quem chama usa o caminho com copia.
 *
 * Abre em "rw" mesmo para ler: aberta so para leitura, a midia passa pelo
 * filtro de localizacao do MediaProvider, 2-5x mais lento (medido).
 */
@Singleton
class TagsPeloDescritor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val python: PythonMetadataBridge,
) {
    suspend fun completarArtistaDoAlbum(
        uri: Uri,
        campos: com.example.ytdown.core.artwork.CamposQueFaltam = com.example.ytdown.core.artwork.CamposQueFaltam(),
    ): Boolean? = withContext(Dispatchers.IO) {
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "rw") }.getOrNull()
            ?: return@withContext null
        pfd.use {
            if (AcessoAoAudio.decidir(lerInicio(it)) != AcessoAoAudio.DESCRITOR) return@withContext null
            python.completarArtistaDoAlbumFd(it.fd, campos).also { mudou ->
                if (mudou == null) {
                    LocalLogger.warning("Descritor recusado, volta para a copia: $uri", tag = "TagsPeloDescritor")
                }
            }
        }
    }

    /** pread: le o inicio sem mexer na posicao do descritor. */
    private fun lerInicio(pfd: ParcelFileDescriptor): ByteArray {
        val buffer = ByteArray(AcessoAoAudio.BYTES_PARA_DECIDIR)
        val lidos = runCatching { Os.pread(pfd.fileDescriptor, buffer, 0, buffer.size, 0) }.getOrDefault(0)
        return buffer.copyOf(lidos.coerceAtLeast(0))
    }
}
