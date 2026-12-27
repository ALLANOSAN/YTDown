package com.example.ytdown.core.backup

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.persistence.entities.FavoriteEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistTrackEntity
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Serializa e lê o backup em JSON versionado, legível (indentado, sem escapar HTML) e sem
 * campos nulos. Toda falha de leitura vira [ResultadoDaLeituraDoBackup.Invalido] com uma
 * mensagem amigável — o arquivo pode ter sido editado à mão ou vir de outra versão do app.
 */
object BackupJson {
    private val gson: Gson = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create()

    private val formatoDoNome = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.US)

    fun serializar(dados: BackupDados): String = gson.toJson(dados)

    fun nomeDeArquivo(agora: Long = System.currentTimeMillis(), fuso: ZoneId = ZoneId.systemDefault()): String {
        val data = Instant.ofEpochMilli(agora).atZone(fuso).format(formatoDoNome)
        return "ytdown-backup-$data.json"
    }

    fun ler(json: String): ResultadoDaLeituraDoBackup {
        if (json.isBlank()) {
            return ResultadoDaLeituraDoBackup.Invalido("Arquivo de backup vazio.")
        }

        val raiz = try {
            JsonParser.parseString(json)
        } catch (e: Exception) {
            return ResultadoDaLeituraDoBackup.Invalido("Arquivo de backup inválido: não é um JSON válido.")
        }
        if (raiz == null || !raiz.isJsonObject) {
            return ResultadoDaLeituraDoBackup.Invalido("Arquivo de backup inválido: esperado um objeto JSON.")
        }

        val objeto = raiz.asJsonObject
        val elementoVersao = objeto.get("versao")
        if (elementoVersao == null || elementoVersao.isJsonNull) {
            return ResultadoDaLeituraDoBackup.Invalido("Arquivo de backup inválido: campo \"versao\" ausente.")
        }
        val primitiva = elementoVersao.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
        if (primitiva == null || !primitiva.isNumber) {
            return ResultadoDaLeituraDoBackup.Invalido("Arquivo de backup inválido: campo \"versao\" deve ser um número.")
        }
        val versao = primitiva.asString.toIntOrNull()
            ?: return ResultadoDaLeituraDoBackup.Invalido("Arquivo de backup inválido: campo \"versao\" inválido.")
        if (versao != BACKUP_VERSAO_ATUAL) {
            return ResultadoDaLeituraDoBackup.Invalido(
                "Backup da versão $versao não é suportado por este app (versão suportada: $BACKUP_VERSAO_ATUAL)."
            )
        }

        return try {
            val cru = gson.fromJson(objeto, BackupCru::class.java)
                ?: return ResultadoDaLeituraDoBackup.Invalido("Arquivo de backup inválido.")
            ResultadoDaLeituraDoBackup.Valido(cru.paraModelo())
        } catch (e: BackupInvalidoException) {
            ResultadoDaLeituraDoBackup.Invalido(e.message ?: "Arquivo de backup inválido.")
        } catch (e: Exception) {
            ResultadoDaLeituraDoBackup.Invalido("Arquivo de backup inválido: estrutura inesperada.")
        }
    }
}

private class BackupInvalidoException(mensagem: String) : Exception(mensagem)

private fun obrigatorio(valor: String?, campo: String): String =
    valor ?: throw BackupInvalidoException("Arquivo de backup inválido: campo obrigatório \"$campo\" ausente.")

// DTOs com tudo nullable: o Gson não respeita valores padrão do Kotlin, então um campo ausente
// ou com tipo errado no JSON precisa ser validado na conversão em vez de explodir em runtime.
private data class BackupCru(
    val versao: Int? = null,
    val exportadoEm: Long? = null,
    val favoritos: List<FavoritoCru?>? = null,
    val playlists: List<PlaylistCru?>? = null,
    val faixasDePlaylist: List<FaixaCru?>? = null,
    val historicoDeBusca: List<HistoricoCru?>? = null,
    val downloads: List<DownloadCru?>? = null,
)

private data class FavoritoCru(
    val id: String? = null,
    val title: String? = null,
    val thumbnail: String? = null,
    val url: String? = null,
    val type: String? = null,
    val createdAt: Long? = null,
)

private data class PlaylistCru(
    val id: String? = null,
    val name: String? = null,
    val description: String? = null,
    val thumbnail: String? = null,
    val createdAt: Long? = null,
)

private data class FaixaCru(
    val playlistId: String? = null,
    val trackId: String? = null,
    val position: Int? = null,
    val addedAt: Long? = null,
)

private data class HistoricoCru(
    val query: String? = null,
    val createdAt: Long? = null,
)

private data class DownloadCru(
    val id: String? = null,
    val url: String? = null,
    val title: String? = null,
    val outputPath: String? = null,
    val status: String? = null,
    val progress: Double? = null,
    val artist: String? = null,
    val album: String? = null,
    val createdAt: Long? = null,
    val albumArtPath: String? = null,
    val artistArtPath: String? = null,
    val format: String? = null,
    val quality: String? = null,
    val type: Int? = null,
    val exportedPath: String? = null,
    val artworkUrl: String? = null,
)

private fun BackupCru.paraModelo(): BackupDados = BackupDados(
    versao = BACKUP_VERSAO_ATUAL,
    exportadoEm = exportadoEm ?: 0L,
    favoritos = favoritos.orEmpty().map { cru ->
        val item = cru ?: throw BackupInvalidoException("Arquivo de backup inválido: favorito vazio.")
        FavoriteEntity(
            id = obrigatorio(item.id, "favoritos.id"),
            title = obrigatorio(item.title, "favoritos.title"),
            thumbnail = item.thumbnail,
            url = obrigatorio(item.url, "favoritos.url"),
            type = obrigatorio(item.type, "favoritos.type"),
            createdAt = item.createdAt ?: 0L,
        )
    },
    playlists = playlists.orEmpty().map { cru ->
        val item = cru ?: throw BackupInvalidoException("Arquivo de backup inválido: playlist vazia.")
        PlaylistEntity(
            id = obrigatorio(item.id, "playlists.id"),
            name = obrigatorio(item.name, "playlists.name"),
            description = item.description,
            thumbnail = item.thumbnail,
            createdAt = item.createdAt ?: 0L,
        )
    },
    faixasDePlaylist = faixasDePlaylist.orEmpty().map { cru ->
        val item = cru ?: throw BackupInvalidoException("Arquivo de backup inválido: faixa de playlist vazia.")
        PlaylistTrackEntity(
            playlistId = obrigatorio(item.playlistId, "faixasDePlaylist.playlistId"),
            trackId = obrigatorio(item.trackId, "faixasDePlaylist.trackId"),
            position = item.position ?: 0,
            addedAt = item.addedAt ?: 0L,
        )
    },
    historicoDeBusca = historicoDeBusca.orEmpty().map { cru ->
        val item = cru ?: throw BackupInvalidoException("Arquivo de backup inválido: busca vazia.")
        HistoricoDeBuscaBackup(
            query = obrigatorio(item.query, "historicoDeBusca.query"),
            createdAt = item.createdAt ?: 0L,
        )
    },
    downloads = downloads.orEmpty().map { cru ->
        val item = cru ?: throw BackupInvalidoException("Arquivo de backup inválido: download vazio.")
        DownloadItemEntity(
            id = obrigatorio(item.id, "downloads.id"),
            url = obrigatorio(item.url, "downloads.url"),
            title = obrigatorio(item.title, "downloads.title"),
            outputPath = obrigatorio(item.outputPath, "downloads.outputPath"),
            status = obrigatorio(item.status, "downloads.status"),
            progress = item.progress ?: 0.0,
            artist = item.artist,
            album = item.album,
            createdAt = item.createdAt ?: 0L,
            albumArtPath = item.albumArtPath,
            artistArtPath = item.artistArtPath,
            format = item.format ?: "mp3",
            quality = item.quality ?: "192",
            type = item.type ?: 0,
            exportedPath = item.exportedPath,
            artworkUrl = item.artworkUrl,
        )
    },
)
