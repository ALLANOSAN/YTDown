package com.example.ytdown.core.business

import com.example.ytdown.DownloadMetadataManager
import com.example.ytdown.core.domain.*
import com.example.ytdown.services.ObservabilityService
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadEngine @Inject constructor(
    private val ytDlp: YtDlpWrapper,
    private val metadataManager: DownloadMetadataManager,
    private val observabilityService: ObservabilityService,
) {
    private val FORMATOS_COM_TAG = setOf("mp3", "m4a", "mp4")

    /** Formatos que o app escreve tags (metadata.py::_gravar_pela_extensao). */
    private fun formatoComTag(caminho: String) =
        caminho.substringAfterLast('.', "").lowercase() in FORMATOS_COM_TAG

    suspend fun downloadAndTag(
        url: VideoUrl,
        outputDir: File,
        metadata: MediaMetadata,
        options: DownloadOptions,
        artworkUrl: String? = null,
        onProgress: ((Int) -> Unit)? = null,
    ): DownloadResult = withContext(Dispatchers.IO) {
        try {
            val finalArtist = metadata.artist?.value?.takeUnless { MetadataUtils.isUnknownMetadata(it) }
                ?: MetadataUtils.guessArtistFromTitle(metadata.title.value)
                ?: "Desconhecido"
            val cleanedMeta = metadata.copy(
                title = MediaTitle(MetadataUtils.normalizeMetadataText(metadata.title.value)),
                artist = ArtistName(finalArtist),
            )
            val result = ytDlp.downloadVideo(url, outputDir, options, cleanedMeta, artworkUrl, onProgress)
            if (result.exitCode.isSuccess() && result.outputPath != null) {
                val gravou = metadataManager.rewriteMetadata(FilePath(result.outputPath), cleanedMeta, artworkUrl = artworkUrl)
                // O Python só grava tags em mp3/m4a/mp4 (metadata.py::_gravar_pela_extensao).
                // mkv/webm/opus/ogg/flac/wav saem sem tag de propósito: o arquivo está bom,
                // então não falha e o worker não apaga o temp nem marca o item.
                if (!gravou.isSuccess() && formatoComTag(result.outputPath)) {
                    LocalLogger.error("Tags nao gravadas em ${result.outputPath} — item falha", tag = "DOWNLOAD_FLOW")
                    return@withContext DownloadResult(ExitCode(1))
                }
            }
            DownloadResult(result.exitCode, result.outputPath)
        } catch (e: Exception) {
            observabilityService.trackError("DownloadEngine", "Falha catastrófica no download de ${url.value}", e)
            DownloadResult(ExitCode(1))
        }
    }
}
