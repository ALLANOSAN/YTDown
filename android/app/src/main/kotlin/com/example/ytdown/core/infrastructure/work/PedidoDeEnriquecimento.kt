package com.example.ytdown.core.infrastructure.work

import androidx.work.Data
import androidx.work.workDataOf
import com.example.ytdown.utils.MetadataUtils

/**
 * O que o download passa ao [EnriquecimentoWorker]: a musica ja exportada e o
 * que se sabia dela na hora de baixar.
 *
 * Artista e album ja chegam limpos: sentinela ("Unknown", "YTDown") vira null
 * e nome de canal ("Banda - Topic") vira o nome da banda — os mesmos filtros
 * que o download aplicava antes de chamar o processador direto.
 */
data class PedidoDeEnriquecimento(
    val downloadId: String,
    val arquivo: String,
    val titulo: String,
    val artista: String?,
    val album: String?,
) {
    fun dados(): Data = workDataOf(
        ID to downloadId,
        ARQUIVO to arquivo,
        TITULO to titulo,
        ARTISTA to artista,
        ALBUM to album,
    )

    companion object {
        private const val ID = "download_id"
        private const val ARQUIVO = "arquivo"
        private const val TITULO = "titulo"
        private const val ARTISTA = "artista"
        private const val ALBUM = "album"

        fun de(downloadId: String, arquivo: String, titulo: String, artista: String?, album: String?) =
            PedidoDeEnriquecimento(
                downloadId = downloadId,
                arquivo = arquivo,
                titulo = titulo,
                artista = MetadataUtils.sanitizeArtist(artista).takeIf { it.isNotBlank() },
                album = album?.trim()?.takeIf {
                    !MetadataUtils.isUnknownMetadata(it) && !it.equals("Unknown Album", ignoreCase = true)
                },
            )

        fun ler(dados: Data): PedidoDeEnriquecimento? {
            val id = dados.getString(ID) ?: return null
            val arquivo = dados.getString(ARQUIVO) ?: return null
            return PedidoDeEnriquecimento(
                downloadId = id,
                arquivo = arquivo,
                titulo = dados.getString(TITULO).orEmpty(),
                artista = dados.getString(ARTISTA),
                album = dados.getString(ALBUM),
            )
        }
    }
}
