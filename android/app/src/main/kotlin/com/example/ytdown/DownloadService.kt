package com.example.ytdown

import android.content.Context
import android.net.Uri
import android.util.LruCache
import com.example.ytdown.core.business.MediaInfoParser
import com.example.ytdown.core.business.YtDlpWrapper
import com.example.ytdown.core.domain.ExitCode
import com.example.ytdown.core.domain.FilePath
import com.example.ytdown.core.domain.MediaMetadata
import com.example.ytdown.core.domain.VideoInfoJson
import com.example.ytdown.core.domain.VideoPreviewItem
import com.example.ytdown.core.domain.VideoUrl
import com.example.ytdown.core.domain.toMimeType
import com.example.ytdown.core.infrastructure.BinaryOrchestrator
import com.example.ytdown.core.infrastructure.MediaScanner
import com.example.ytdown.core.media.CopiaParaRegravar
import com.example.ytdown.services.StorageService
import com.example.ytdown.utils.LocalLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

class MetadataTools(val scanner: MediaScanner)

@Singleton
class DownloadMetadataManager
@Inject
constructor(
    private val tools: MetadataTools,
    private val parser: MediaInfoParser,
    private val ytDlp: YtDlpWrapper,
    private val storageService: StorageService,
    private val orchestrator: BinaryOrchestrator,
    @param:ApplicationContext private val context: Context
) {
    private val infoCache = LruCache<String, VideoInfoJson>(50)

    fun fetchVideoInfo(url: VideoUrl): VideoInfoJson {
        infoCache.get(url.value)?.let { return it }
        val json = ytDlp.fetchVideoInfo(url.value, orchestrator.getAppFilesDir())
        if (!json.optBoolean("success", false)) {
            throw IllegalStateException(json.optString("error", "Falha ao buscar informações do vídeo"))
        }
        return VideoInfoJson(json.toString()).also { infoCache.put(url.value, it) }
    }

    fun parseEntries(infoJson: VideoInfoJson): List<VideoPreviewItem> = parser.parseEntries(infoJson)

    /** Playlist marcada na raiz ou em `data`, ou com mais de uma entrada. */
    fun isPlaylist(infoJson: VideoInfoJson): Boolean {
        val json = JSONObject(infoJson.value)
        return listOfNotNull(json, json.optJSONObject("data")).any {
            it.optBoolean("is_playlist", false) ||
                it.optString("_type").equals("playlist", ignoreCase = true) ||
                (it.optJSONArray("entries")?.length() ?: 0) > 1
        }
    }

    fun guessArtistFromTitle(title: String): String? = parser.guessArtistFromTitle(title)

    suspend fun rewriteMetadata(
        path: FilePath,
        metadata: MediaMetadata,
        exportedPath: String? = null,
        artworkUrl: String? = null
    ): ExitCode {
        val target = exportedPath?.takeIf { it.isNotBlank() } ?: path.value
        val resolvedArtworkUrl = resolveArtworkUrl(artworkUrl)

        // ytDlp.rewriteMetadata() é bloqueante (Python): na Main thread dava ANR ao salvar.
        return withContext(Dispatchers.IO) {
            try {
                if (target.startsWith("content://")) {
                    return@withContext rewriteMetadataOnContentUri(target, metadata, resolvedArtworkUrl)
                }
                regravar(target, metadata, resolvedArtworkUrl).also { result ->
                    if (result.isSuccess()) tools.scanner.scanSync(FilePath(target), FilePath(target).toMimeType())
                }
            } finally {
                if (resolvedArtworkUrl != artworkUrl) {
                    File(resolvedArtworkUrl ?: "").takeIf { it.exists() }?.delete()
                }
            }
        }
    }

    private fun regravar(filePath: String, metadata: MediaMetadata, artworkUrl: String?): ExitCode =
        ytDlp.rewriteMetadata(
            filePath = filePath,
            title = metadata.title.value,
            artist = metadata.artist.value,
            album = metadata.album.value,
            artworkUrl = artworkUrl
        )

    /** Capa em content:// vira arquivo temporário no cache, que o Python consegue abrir. */
    private fun resolveArtworkUrl(artworkUrl: String?): String? {
        if (artworkUrl.isNullOrBlank()) return null
        if (!artworkUrl.startsWith("content://")) return artworkUrl

        val uri = Uri.parse(artworkUrl)
        val extension = when (context.contentResolver.getType(uri)) {
            "image/png" -> ".png"
            "image/webp" -> ".webp"
            else -> ".jpg"
        }
        val tempArtworkFile = File(context.cacheDir, "ytdown-artwork-${System.currentTimeMillis()}$extension")
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempArtworkFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            tempArtworkFile.absolutePath
        } catch (e: Exception) {
            tempArtworkFile.delete()
            null
        }
    }

    private suspend fun rewriteMetadataOnContentUri(
        exportedUri: String,
        metadata: MediaMetadata,
        artworkUrl: String?
    ): ExitCode {
        // A extensao sai do conteudo, nunca do caminho: a URI do MediaStore nao
        // tem ponto, o padrao "mp3" fazia o Mutagen colar ID3 na frente do m4a.
        val crua = File(context.cacheDir, "ytdown-metadata-${System.currentTimeMillis()}.bin")
        var tempFile: File? = null
        try {
            context.contentResolver.openInputStream(Uri.parse(exportedUri))?.use { input ->
                crua.outputStream().use { output -> input.copyTo(output) }
            } ?: return ExitCode(1)

            tempFile = CopiaParaRegravar.preparar(crua, context.cacheDir)
            if (tempFile == null) {
                LocalLogger.error("Formato que o Mutagen nao grava, edicao recusada: $exportedUri", tag = "DownloadService")
                return ExitCode(1)
            }

            val result = regravar(tempFile.absolutePath, metadata, artworkUrl)
            if (!result.isSuccess()) return result
            val synced = storageService.syncEditedExportedFile(context, tempFile.absolutePath, exportedUri)
            return if (synced) result else ExitCode(1)
        } finally {
            crua.delete()
            tempFile?.delete()
        }
    }
}
