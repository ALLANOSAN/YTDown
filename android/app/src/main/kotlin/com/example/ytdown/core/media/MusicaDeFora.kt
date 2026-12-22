package com.example.ytdown.core.media

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.utils.MetadataUtils
import java.io.File
import java.net.URLDecoder

/**
 * Musica aberta de fora do app ("Abrir com YTDown" no gerenciador de arquivos,
 * no WhatsApp...). Vira um item so para o player: nao entra na biblioteca nem
 * no banco. O player ja toca `content://` (e assim que toca a pasta SAF).
 */
object MusicaDeFora {

    private const val VIEW = "android.intent.action.VIEW"

    /** Pedido de abrir um audio? "application/ogg" e audio tambem. */
    fun ehAudio(acao: String?, tipo: String?, uri: String?): Boolean =
        acao == VIEW && uri != null && (tipo?.startsWith("audio/") == true || tipo == "application/ogg")

    fun de(uri: String, nomeDoArquivo: String?, titulo: String?, artista: String?, album: String?): DownloadItemEntity {
        // file:// (gerenciadores antigos) vira caminho; content:// fica como esta.
        val caminho = if (uri.startsWith("file://")) {
            URLDecoder.decode(uri.removePrefix("file://").replace("+", "%2B"), "UTF-8")
        } else uri
        val nome = nomeDoArquivo ?: caminho.takeIf { !it.startsWith("content://") }?.let { File(it).name }
        return DownloadItemEntity(
            // Prefixo proprio: nunca colide com um id da biblioteca.
            id = "externo:$uri",
            url = uri,
            title = titulo?.takeIf { !MetadataUtils.isUnknownMetadata(it) }
                ?: nome?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                ?: "Música",
            outputPath = "",
            status = "completed",
            progress = 1.0,
            artist = artista?.takeIf { !MetadataUtils.isUnknownMetadata(it) }.orEmpty(),
            album = album?.takeIf { !MetadataUtils.isUnknownMetadata(it) }.orEmpty(),
            exportedPath = caminho,
        )
    }
}
