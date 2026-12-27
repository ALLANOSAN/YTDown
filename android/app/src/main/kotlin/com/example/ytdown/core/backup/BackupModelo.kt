package com.example.ytdown.core.backup

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.persistence.entities.FavoriteEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistTrackEntity

/** Versão do formato do arquivo de backup. Suba junto quando o formato mudar. */
const val BACKUP_VERSAO_ATUAL = 1

/**
 * Conteúdo completo do banco local. Os nomes das propriedades são as chaves do JSON
 * (`versao`, `exportadoEm`, `favoritos`, `playlists`, `faixasDePlaylist`, `historicoDeBusca`,
 * `downloads`), então renomear uma delas quebra a compatibilidade do arquivo.
 */
data class BackupDados(
    val versao: Int = BACKUP_VERSAO_ATUAL,
    val exportadoEm: Long = 0L,
    val favoritos: List<FavoriteEntity> = emptyList(),
    val playlists: List<PlaylistEntity> = emptyList(),
    val faixasDePlaylist: List<PlaylistTrackEntity> = emptyList(),
    val historicoDeBusca: List<HistoricoDeBuscaBackup> = emptyList(),
    val downloads: List<DownloadItemEntity> = emptyList(),
)

/**
 * O id autoincremental de `search_history` fica de fora: ao importar, a linha ganha um id novo
 * e o índice único de `query` é quem impede duplicata.
 */
data class HistoricoDeBuscaBackup(
    val query: String,
    val createdAt: Long = 0L,
)

data class ContagensDeBackup(
    val downloads: Int = 0,
    val playlists: Int = 0,
    val faixasDePlaylist: Int = 0,
    val favoritos: Int = 0,
    val historicoDeBusca: Int = 0,
    val faixasIgnoradas: Int = 0,
)

sealed class ResultadoDaLeituraDoBackup {
    data class Valido(val dados: BackupDados) : ResultadoDaLeituraDoBackup()
    data class Invalido(val mensagem: String) : ResultadoDaLeituraDoBackup()
}

sealed class ResultadoDaImportacao {
    data class Importado(val contagens: ContagensDeBackup) : ResultadoDaImportacao()
    data class Invalido(val mensagem: String) : ResultadoDaImportacao()
}

data class BackupExportado(
    val json: String,
    val contagens: ContagensDeBackup,
)

/**
 * Download salvo como "downloading" é um worker que morreu no meio. Ao restaurar ele vira
 * "pending" (com progresso zerado) para a fila retomar em vez de ficar travado para sempre.
 */
fun normalizarDownloadParaBackup(item: DownloadItemEntity): DownloadItemEntity =
    if (item.status == "downloading") item.copy(status = "pending", progress = 0.0) else item

/** Textos do snackbar das Configurações, com as contagens do que foi exportado/importado. */
object MensagensDeBackup {
    fun exportacao(contagens: ContagensDeBackup): String =
        "Backup exportado: ${resumo(contagens)}."

    fun importacao(contagens: ContagensDeBackup): String {
        val extra = if (contagens.faixasIgnoradas > 0) {
            " · ${quantidade(contagens.faixasIgnoradas, "faixa ignorada", "faixas ignoradas")} (referência ausente)"
        } else {
            ""
        }
        return "Backup importado: ${resumo(contagens)}$extra."
    }

    private fun resumo(contagens: ContagensDeBackup): String {
        val partes = listOf(
            quantidade(contagens.downloads, "download", "downloads"),
            quantidade(contagens.playlists, "playlist", "playlists"),
            quantidade(contagens.faixasDePlaylist, "faixa", "faixas"),
            quantidade(contagens.favoritos, "favorito", "favoritos"),
            quantidade(contagens.historicoDeBusca, "busca", "buscas"),
        )
        return partes.dropLast(1).joinToString(", ") + " e " + partes.last()
    }

    private fun quantidade(valor: Int, singular: String, plural: String): String =
        "$valor ${if (valor == 1) singular else plural}"
}
