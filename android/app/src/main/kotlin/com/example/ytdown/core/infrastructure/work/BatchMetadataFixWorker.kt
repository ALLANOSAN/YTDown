package com.example.ytdown.core.infrastructure.work

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.ytdown.core.artwork.ArtworkCacheManager
import com.example.ytdown.core.artwork.PythonMetadataBridge
import com.example.ytdown.core.business.RepairTarget
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.CoverArtArchiveService
import com.example.ytdown.services.DatabaseService
import com.example.ytdown.services.MusicBrainzService
import com.example.ytdown.utils.LocalLogger
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Botão "Adicionar ID3": MusicBrainz → Cover Art Archive → Mutagen (grava no arquivo).
 * NÃO baixa foto do artista (FanArt.tv).
 */
@HiltWorker
class BatchMetadataFixWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val databaseService: DatabaseService,
    private val musicBrainzService: MusicBrainzService,
    private val coverArtService: CoverArtArchiveService,
    private val artworkCacheManager: ArtworkCacheManager,
    private val pythonMetadataBridge: PythonMetadataBridge
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        var successCount = 0
        var errorCount = 0
        for (song in alvos(databaseService.getLibraryAudios(), inputData.getString("TARGET_ID"))) {
            try {
                if (corrigir(song)) successCount++ else errorCount++
            } catch (e: Exception) {
                LocalLogger.error("Erro ao corrigir ${song.title}: ${e.message}", tag = TAG)
                errorCount++
            }
        }
        Log.d(TAG, "Concluído: $successCount sucessos, $errorCount erros")
        Result.success()
    }

    /** False quando o arquivo não foi encontrado. */
    private suspend fun corrigir(song: DownloadItemEntity): Boolean {
        val targetPath = caminhoParaReparo(song)
        if (targetPath == null) {
            Log.w(TAG, "Arquivo não encontrado: ${song.title}")
            return false
        }
        val searchTitle = song.title.trim()
        val searchArtist = song.artist?.trim() ?: ""
        val mbResult = musicBrainzService.searchRecording(searchTitle, searchArtist)

        val finalTitle = mbResult?.title ?: searchTitle
        val finalArtist = mbResult?.artist ?: searchArtist.ifBlank { "Artista Desconhecido" }
        val finalAlbum = mbResult?.album ?: song.album ?: "Álbum Desconhecido"
        val albumArtPath = mbResult?.let { capaDoAlbum(it, finalArtist, finalAlbum, finalTitle) }

        pythonMetadataBridge.writeFullMetadata(
            path = targetPath,
            title = finalTitle,
            artist = finalArtist,
            album = finalAlbum,
            year = mbResult?.year,
            albumArt = albumArtPath,
            trackNumber = mbResult?.trackNumber
        )
        // Banco atualizado SEM foto do artista
        databaseService.updateDownload(
            song.copy(
                title = finalTitle,
                artist = finalArtist,
                album = finalAlbum,
                albumArtPath = albumArtPath ?: song.albumArtPath
            )
        )
        return true
    }

    /** Capa do Cover Art Archive, pelo cache quando já baixada. */
    private suspend fun capaDoAlbum(mb: MusicBrainzRecording, artist: String, album: String, title: String): String? {
        if (mb.releaseGroupId == null && mb.releaseId == null) return null
        val cacheKey = artworkCacheManager.chaveDaCapa(artist, album, title)
        artworkCacheManager.getCachedAlbumArt(cacheKey)?.let { return it.absolutePath }
        val bytes = if (mb.releaseGroupId != null) {
            coverArtService.downloadAlbumArt(mb.releaseGroupId, mb.releaseId)
        } else {
            coverArtService.downloadAlbumArt(mb.releaseId!!)
        }
        return bytes?.let { artworkCacheManager.saveToAlbumCache(cacheKey, it).absolutePath }
    }

    companion object {
        private const val TAG = "BatchMetadataFix"

        /**
         * Com alvo, só a faixa dele; sem alvo, a biblioteca inteira ("reparar tudo"); alvo
         * desconhecido não repara nada em vez de varrer tudo por engano.
         */
        fun alvos(biblioteca: List<DownloadItemEntity>, targetId: String?): List<DownloadItemEntity> =
            if (targetId.isNullOrBlank()) biblioteca else biblioteca.filter { it.id == targetId }

        /**
         * Arquivo que o Mutagen consegue regravar. Download concluído tem `exportedPath` em
         * `content://`: testar só ele com `File.exists()` dava "não encontrado" para toda música baixada.
         */
        fun caminhoParaReparo(
            song: DownloadItemEntity,
            // isFile, não exists: o outputPath de download exportado é a pasta.
            existe: (String) -> Boolean = { File(it).isFile },
        ): String? = (RepairTarget.resolver(song.outputPath, song.exportedPath, existe) as? RepairTarget.Arquivo)?.path
    }
}
