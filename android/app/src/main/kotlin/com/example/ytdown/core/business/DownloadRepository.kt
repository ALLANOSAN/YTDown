package com.example.ytdown.core.business

import androidx.paging.*
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.StorageResolver
import com.example.ytdown.core.infrastructure.persistence.DownloadDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadRepository @Inject constructor(
    private val dao: DownloadDao,
    private val storage: StorageResolver,
) {

    fun stream(): Flow<List<DownloadItemEntity>> = dao.getAllDownloads()

    /** Paging3 com 30 itens por página, filtrando por busca e tipo (0=áudio, 1=vídeo, null=todos). */
    fun streamPaged(query: String = "", typeFilter: Int? = null): Flow<PagingData<DownloadItemEntity>> = Pager(
        config = PagingConfig(pageSize = 30, prefetchDistance = 10, enablePlaceholders = false),
        pagingSourceFactory = { dao.getDownloadsPaged() },
    ).flow.map { pagingData ->
        pagingData.filter { item ->
            (typeFilter == null || item.type == typeFilter) &&
                (
                    query.isBlank() ||
                        item.title.contains(query, ignoreCase = true) ||
                        item.artist?.contains(query, ignoreCase = true) == true
                    )
        }
    }

    suspend fun find(id: String): DownloadItemEntity? = dao.getById(id)

    /**
     * Tira o próximo da fila e o marca "downloading" com um UPDATE atômico, depois relê a linha
     * (com a capa que tiver chegado no meio). Se outro o tirou antes, tenta o seguinte.
     */
    suspend fun reservarProximo(): DownloadItemEntity? {
        repeat(TENTATIVAS_DE_RESERVA) {
            val proximo = dao.getNextPending() ?: return null
            if (dao.marcarBaixandoSeNaFila(proximo.id) == 1) return dao.getById(proximo.id)
        }
        return null
    }

    /** Capa gravada agora no banco (pode ter chegado depois da reserva); vazia vira null. */
    suspend fun capaAtual(id: String): String? = dao.getById(id)?.artworkUrl?.takeIf { it.isNotBlank() }

    /** Libera itens travados em "downloading" de um worker anterior abortado. */
    suspend fun resetStuckDownloading() = dao.resetStuckDownloading()

    /** Capa do lote que chegou depois do enfileiramento (ver CapaEmParalelo). */
    suspend fun preencherCapaDosPendentes(ids: List<String>, artworkUrl: String): Int =
        dao.preencherCapaDosPendentes(ids, artworkUrl)

    suspend fun persist(item: DownloadItemEntity) = dao.upsert(item)

    /** Progresso atomico, sem regravar o status (ver DownloadDao). */
    suspend fun updateProgress(id: String, progress: Double) = dao.updateProgressIfDownloading(id, progress)

    suspend fun delete(id: String) {
        val item = dao.getById(id) ?: return
        dao.delete(item)
        // outputPath guarda a PASTA de destino: só apaga se for arquivo de fato, para não levar a pasta do usuário.
        if (item.outputPath.isNotBlank()) {
            runCatching { File(item.outputPath).takeIf { it.isFile }?.delete() }
        }
        item.exportedPath?.let { storage.deleteFromPublicCollection(it) }
    }

    private companion object {
        const val TENTATIVAS_DE_RESERVA = 5
    }
}
