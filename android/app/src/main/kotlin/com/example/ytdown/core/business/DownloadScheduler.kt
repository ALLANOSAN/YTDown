package com.example.ytdown.core.business

import androidx.paging.PagingData
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.domain.DownloadOptions
import com.example.ytdown.core.domain.DownloadType
import com.example.ytdown.core.domain.FilePath
import com.example.ytdown.core.domain.MediaMetadata
import com.example.ytdown.core.domain.VideoUrl
import com.example.ytdown.core.infrastructure.StorageResolver
import com.example.ytdown.core.infrastructure.work.DownloadWorker
import com.example.ytdown.utils.LocalLogger
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import javax.inject.Inject

/**
 * Agenda downloads para o [DownloadWorker]: cada item vira "pending" no banco e UM worker foreground
 * ("yt_download_queue") drena a fila segurando um wakelock para a sessão toda.
 *
 * O design antigo (um worker expedited POR item, encadeado) estacionava a fila com o app em segundo
 * plano, quebrava a cadeia no primeiro cancelamento e esgotava a cota de expedited do Android.
 */
class DownloadScheduler @Inject constructor(
    private val repository: DownloadRepository,
    private val workManager: WorkManager,
    private val storage: StorageResolver,
) {
    fun stream(): Flow<List<DownloadItemEntity>> = repository.stream()

    fun streamPaged(query: String = "", typeFilter: Int? = null): Flow<PagingData<DownloadItemEntity>> =
        repository.streamPaged(query, typeFilter)

    suspend fun schedule(
        url: VideoUrl,
        path: FilePath,
        meta: MediaMetadata,
        options: DownloadOptions,
        artworkUrl: String? = null,
    ) {
        LocalLogger.debug(
            "Scheduling: Artist=${meta.artist.value}, Album=${meta.album.value}, Title=${meta.title.value}",
            tag = "DownloadScheduler",
        )
        repository.persist(buildEntity(url.value, path, meta, options, artworkUrl))
        enqueueQueueWorker()
    }

    /**
     * Agenda uma playlist para download SERIAL. Os itens viram "pending" na ordem real da playlist
     * (createdAt crescente, com +index para não empatar no mesmo milissegundo); sem índice, a recebida.
     */
    suspend fun schedulePlaylist(folder: FilePath, items: List<PlaylistItem>) {
        if (items.isEmpty()) return
        val baseTime = System.currentTimeMillis()
        items.sortedBy { it.index ?: Int.MAX_VALUE }.forEachIndexed { index, spec ->
            repository.persist(buildEntity(spec.url, folder, spec.meta, spec.options, spec.artworkUrl, baseTime + index))
        }
        enqueueQueueWorker()
    }

    /** Reagenda um download que falhou mantendo o mesmo id (o destino já está em outputPath). */
    suspend fun retry(item: DownloadItemEntity) {
        repository.persist(item.copy(status = "pending", progress = 0.0))
        enqueueQueueWorker()
    }

    /** Reagenda todos os itens cujo status for "failed". */
    suspend fun retryAll(items: List<DownloadItemEntity>) {
        items.filter { it.status == "failed" }.forEach { retry(it) }
    }

    /**
     * APPEND_OR_REPLACE, nao KEEP: com KEEP, item adicionado quando o worker ja tinha visto a fila
     * vazia ficava "pending" ate o proximo download. Com APPEND o novo roda depois do atual.
     */
    private fun enqueueQueueWorker() {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(QUEUE_WORK_NAME)
            .build()
        workManager.enqueueUniqueWork(QUEUE_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    // O título é guardado cru (dado de exibição); quem monta nome de arquivo sanitiza na hora.
    // outputPath guarda a PASTA de destino.
    private fun buildEntity(
        url: String,
        path: FilePath,
        meta: MediaMetadata,
        options: DownloadOptions,
        artworkUrl: String?,
        createdAt: Long = System.currentTimeMillis(),
    ) = DownloadItemEntity(
        id = UUID.randomUUID().toString(),
        url = url,
        title = meta.title.value,
        outputPath = path.value,
        status = "pending",
        progress = 0.0,
        artist = meta.artist.value,
        album = meta.album.value,
        type = if (options.type == DownloadType.AUDIO) 0 else 1,
        format = options.format,
        quality = options.quality,
        createdAt = createdAt,
        artworkUrl = artworkUrl,
    )

    companion object {
        const val QUEUE_WORK_NAME = "yt_download_queue"
    }
}

/** Um item a ser baixado em cadeia (playlist), montado fora da UI. */
data class PlaylistItem(
    val url: String,
    val meta: MediaMetadata,
    val options: DownloadOptions,
    val artworkUrl: String? = null,
    val index: Int? = null,
)
