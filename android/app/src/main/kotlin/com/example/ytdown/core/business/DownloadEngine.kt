package com.example.ytdown.core.business

import com.example.ytdown.DownloadMetadataManager
import com.example.ytdown.core.domain.ArtistName
import com.example.ytdown.core.domain.DownloadOptions
import com.example.ytdown.core.domain.ExitCode
import com.example.ytdown.core.domain.FilePath
import com.example.ytdown.core.domain.MediaMetadata
import com.example.ytdown.core.domain.MediaTitle
import com.example.ytdown.core.domain.VideoUrl
import com.example.ytdown.services.ObservabilityService
import com.example.ytdown.utils.MetadataUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class DownloadEngine(
    private val ytDlp: YtDlpWrapper,
    private val metadataManager: DownloadMetadataManager,
    private val observabilityService: ObservabilityService,
) {
    suspend fun downloadAndTag(
        url: VideoUrl,
        outputDir: File,
        metadata: MediaMetadata,
        options: DownloadOptions,
        artworkUrl: String? = null,
        onProgress: ((Int) -> Unit)? = null,
    ): DownloadResult = withContext(Dispatchers.IO) {
        try {
            val finalArtist = metadata.artist.value.takeUnless { MetadataUtils.isUnknownMetadata(it) }
                ?: MetadataUtils.guessArtistFromTitle(metadata.title.value)
                ?: "Desconhecido"
            val cleanedMeta = metadata.copy(
                title = MediaTitle(MetadataUtils.normalizeMetadataText(metadata.title.value)),
                artist = ArtistName(finalArtist),
            )
            ytDlp.downloadVideo(url, outputDir, options, cleanedMeta, artworkUrl, onProgress).also { result ->
                if (result.exitCode.isSuccess() && result.outputPath != null) {
                    metadataManager.rewriteMetadata(FilePath(result.outputPath), cleanedMeta, artworkUrl = artworkUrl)
                }
            }
        } catch (e: Exception) {
            observabilityService.trackError("DownloadEngine", "Falha catastrófica no download de ${url.value}", e)
            DownloadResult(ExitCode(1))
        }
    }
}
