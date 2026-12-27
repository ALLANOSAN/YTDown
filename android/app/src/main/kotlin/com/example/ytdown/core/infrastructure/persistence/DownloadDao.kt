package com.example.ytdown.core.infrastructure.persistence

import androidx.paging.PagingSource
import androidx.room.*
import com.example.ytdown.core.domain.DownloadItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    // Ordem de exibição (createdAt DESC) = download mais novo no topo.
    // Igual a favoritos, histórico e playlists. A ORDEM DA FILA é outro
    // contrato (getNextPending, FIFO por ASC) e não muda aqui.
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun getAllDownloads(): Flow<List<DownloadItemEntity>>

    // Paging3 — carrega por página, começando pelo mais novo.
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun getDownloadsPaged(): PagingSource<Int, DownloadItemEntity>

    // @Upsert (UPDATE, senao INSERT) e nao REPLACE: REPLACE apaga a linha e
    // insere de novo, e o ON DELETE CASCADE de playlist_tracks tirava a musica
    // de todas as playlists a cada reparo, capa ou progresso de download.
    @Upsert
    suspend fun upsert(item: DownloadItemEntity)

    /**
     * Progresso sem ler-e-regravar o item inteiro, e so enquanto o status for
     * "downloading": a atualizacao atrasada de progresso regravava o item lido
     * antes do status final e o download voltava para "downloading".
     */
    @Query("UPDATE downloads SET progress = :progress WHERE id = :id AND status = 'downloading'")
    suspend fun updateProgressIfDownloading(id: String, progress: Double)

    @Update
    suspend fun update(item: DownloadItemEntity)

    @Delete
    suspend fun delete(item: DownloadItemEntity)

    /**
     * Capa do lote que chegou depois do enfileiramento: só nos itens sem capa que ainda não
     * terminaram. Inclui "downloading": o worker reserva o item em milissegundos, antes de a capa
     * chegar, e relê a capa do banco logo antes de chamar o download. Devolve quantos mudaram.
     */
    @Query(
        "UPDATE downloads SET artworkUrl = :artworkUrl " +
            "WHERE id IN (:ids) AND status IN ('pending','queued','downloading') AND (artworkUrl IS NULL OR artworkUrl = '')",
    )
    suspend fun preencherCapaDosPendentes(ids: List<String>, artworkUrl: String): Int

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getById(id: String): DownloadItemEntity?

    /**
     * Próximo item da fila, na ordem de inserção (createdAt ASC).
     * A fila é drenada por UM único worker foreground; isso garante que o
     * download continue mesmo com a tela off / app em segundo plano.
     */
    @Query("SELECT * FROM downloads WHERE status IN ('pending','queued') ORDER BY createdAt ASC LIMIT 1")
    suspend fun getNextPending(): DownloadItemEntity?

    /**
     * Reserva atômica: marca "downloading" só se o item ainda está na fila. Ler e regravar a
     * entidade inteira apagava a capa que chegasse entre as duas chamadas. Devolve 1 se reservou.
     */
    @Query("UPDATE downloads SET status = 'downloading', progress = 0.0 WHERE id = :id AND status IN ('pending','queued')")
    suspend fun marcarBaixandoSeNaFila(id: String): Int

    /** Resgata itens travados em "downloading" (worker morto sem graça) para "pending". */
    @Query("UPDATE downloads SET status = 'pending', progress = 0.0 WHERE status = 'downloading'")
    suspend fun resetStuckDownloading()

    @Query("SELECT * FROM downloads")
    suspend fun getAllDownloadsSync(): List<DownloadItemEntity>

    @Query("SELECT id FROM downloads")
    suspend fun getAllDownloadIds(): List<String>

    /**
     * Importação de backup: só insere o que ainda não existe no aparelho.
     * Devolve -1 para cada linha ignorada por conflito de chave primária.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDownloadsIfAbsent(items: List<DownloadItemEntity>): List<Long>

    @Query("SELECT * FROM downloads WHERE status = 'completed' ORDER BY createdAt DESC LIMIT :limit")
    fun getRecentlyAdded(limit: Int): Flow<List<DownloadItemEntity>>

    @Query("SELECT DISTINCT artist FROM downloads WHERE artist IS NOT NULL AND artist != '' ORDER BY artist ASC")
    fun getDistinctArtists(): Flow<List<String>>

    @Query("SELECT DISTINCT album FROM downloads WHERE album IS NOT NULL AND album != '' ORDER BY album ASC")
    fun getDistinctAlbums(): Flow<List<String>>

    @Query("SELECT * FROM downloads WHERE title LIKE '%' || :query || '%' OR artist LIKE '%' || :query || '%'")
    fun searchLibrary(query: String): Flow<List<DownloadItemEntity>>
}
