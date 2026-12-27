package com.example.ytdown.core.backup

import androidx.room.withTransaction
import com.example.ytdown.core.infrastructure.persistence.AppDatabase
import com.example.ytdown.core.infrastructure.persistence.entities.SearchHistoryEntity
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Exporta e importa o banco local em JSON. A importação nunca apaga dados: só insere o que
 * falta, numa transação e na ordem que respeita as foreign keys
 * (downloads -> playlists -> playlist_tracks -> favorites -> search_history).
 */
@Singleton
class GerenciadorDeBackup @Inject constructor(
    private val db: AppDatabase,
) {

    /** Lê todas as tabelas numa transação e devolve o JSON pronto para gravar via SAF. */
    suspend fun exportarJson(agora: Long = System.currentTimeMillis()): BackupExportado = db.withTransaction {
        val downloadDao = db.downloadDao()
        val libraryDao = db.libraryDao()
        val dados = BackupDados(
            versao = BACKUP_VERSAO_ATUAL,
            exportadoEm = agora,
            favoritos = libraryDao.getAllFavoritesSync(),
            playlists = libraryDao.getAllPlaylistsSync(),
            faixasDePlaylist = libraryDao.getAllPlaylistTracksSync(),
            historicoDeBusca = libraryDao.getAllSearchHistorySync()
                .map { HistoricoDeBuscaBackup(query = it.query, createdAt = it.createdAt) },
            downloads = downloadDao.getAllDownloadsSync().map(::normalizarDownloadParaBackup),
        )
        val contagens = ContagensDeBackup(
            downloads = dados.downloads.size,
            playlists = dados.playlists.size,
            faixasDePlaylist = dados.faixasDePlaylist.size,
            favoritos = dados.favoritos.size,
            historicoDeBusca = dados.historicoDeBusca.size,
        )
        BackupExportado(json = BackupJson.serializar(dados), contagens = contagens)
    }

    suspend fun importarJson(json: String): ResultadoDaImportacao =
        when (val leitura = BackupJson.ler(json)) {
            is ResultadoDaLeituraDoBackup.Invalido -> ResultadoDaImportacao.Invalido(leitura.mensagem)
            is ResultadoDaLeituraDoBackup.Valido -> importar(leitura.dados)
        }

    suspend fun importar(backup: BackupDados): ResultadoDaImportacao = try {
        db.withTransaction {
            val downloadDao = db.downloadDao()
            val libraryDao = db.libraryDao()
            val estado = EstadoAtualDoBanco(
                idsDeDownloads = downloadDao.getAllDownloadIds().toSet(),
                idsDePlaylists = libraryDao.getAllPlaylistIds().toSet(),
                idsDeFavoritos = libraryDao.getAllFavoriteIds().toSet(),
                consultasDeHistorico = libraryDao.getAllSearchQueries().toSet(),
                chavesDeFaixas = libraryDao.getAllPlaylistTrackKeys()
                    .map { it.playlistId to it.trackId }
                    .toSet(),
            )
            val plano = CalculadoraDeImportacao.calcular(backup, estado)

            // A ordem respeita as foreign keys: downloads e playlists antes das faixas.
            val downloads = inserir(plano.downloads, downloadDao::insertDownloadsIfAbsent)
            val playlists = inserir(plano.playlists, libraryDao::insertPlaylistsIfAbsent)
            val faixas = inserir(plano.faixasDePlaylist, libraryDao::insertPlaylistTracksIfAbsent)
            val favoritos = inserir(plano.favoritos, libraryDao::insertFavoritesIfAbsent)
            val historico = inserir(
                plano.historicoDeBusca.map { SearchHistoryEntity(query = it.query, createdAt = it.createdAt) },
                libraryDao::insertSearchHistoryIfAbsent,
            )
            ResultadoDaImportacao.Importado(
                ContagensDeBackup(
                    downloads = downloads,
                    playlists = playlists,
                    faixasDePlaylist = faixas,
                    favoritos = favoritos,
                    historicoDeBusca = historico,
                    faixasIgnoradas = plano.faixasIgnoradas,
                )
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ResultadoDaImportacao.Invalido(
            "Não foi possível importar o backup: ${e.message ?: "erro desconhecido"}"
        )
    }

    private suspend fun <T> inserir(itens: List<T>, gravar: suspend (List<T>) -> List<Long>): Int =
        if (itens.isEmpty()) 0 else gravar(itens).count { it != -1L }
}
