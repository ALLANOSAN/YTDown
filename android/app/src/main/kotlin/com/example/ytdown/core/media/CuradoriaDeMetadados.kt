package com.example.ytdown.core.media

import com.example.ytdown.core.artwork.ArtworkCacheManager
import com.example.ytdown.core.metadata.MetadataExtractor
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.BuscaDeGravacao
import com.example.ytdown.services.BuscadorDeGravacao
import com.example.ytdown.services.CoverArtArchiveService
import com.example.ytdown.services.LastfmService
import com.example.ytdown.services.MusicBrainzService
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Duracao do audio em ms (arquivo ou content://), ou null se ilegivel. */
internal suspend fun duracaoDoAudio(metadataExtractor: MetadataExtractor, audioPath: String): Long? =
    withContext(Dispatchers.IO) {
        metadataExtractor.extract(audioPath).duration.takeIf { it > 0L }
    }

/**
 * Busca de gravacao (MusicBrainz com fallback do Discogs) e resolucao de capa (Cover Art
 * Archive e fallback de iTunes/Deezer) para o pipeline de importacao. Fica separado do
 * MediaImportProcessor para o processador cuidar so do fluxo de gravacao das tags.
 */
internal class CuradoriaDeMetadados(
    private val musicBrainzService: MusicBrainzService,
    private val buscadorDeGravacao: BuscadorDeGravacao,
    private val coverArtService: CoverArtArchiveService,
    private val lastfmService: LastfmService,
    private val artworkCacheManager: ArtworkCacheManager,
    private val metadataExtractor: MetadataExtractor,
    private val log: (String) -> Unit,
) {

    /** MusicBrainz (ou Discogs, se ele nao tiver a faixa), com a duracao para separar original, regravacao e ao vivo. */
    suspend fun buscarGravacao(audioPath: String, title: String, artist: String): MusicBrainzRecording? {
        val achado = (buscadorDeGravacao.consultar(title, artist, duracaoDoAudio(metadataExtractor, audioPath)) as? BuscaDeGravacao.Encontrada)
            ?.gravacao
        log("MusicBrainz busca com artista: ${achado != null} -> título=\"${achado?.title}\" artista=\"${achado?.artist}\"")
        if (achado != null || artist.isBlank()) return achado

        log("MusicBrainz sem resultados c/ artista. Tentando só com título: \"$title\"")
        val fallback = musicBrainzService.searchRecording(title, "") ?: return null
        // So aceita se o artista bater. Normalizado: o MusicBrainz mistura apostrofo U+2019
        // com ASCII e alterna caixa no catalogo da mesma banda.
        if (MetadataUtils.normalizeForMatch(artist) == MetadataUtils.normalizeForMatch(fallback.artist)) {
            log("MusicBrainz fallback aceito: \"${fallback.title}\" artista=\"${fallback.artist}\"")
            return fallback
        }
        log("MusicBrainz fallback REJEITADO: artista diverge (esperado=\"$artist\", obtido=\"${fallback.artist}\")")
        return null
    }

    /** PASSO 3: capa do Cover Art Archive pelos IDs do MusicBrainz. */
    suspend fun capaDoCoverArt(mb: MusicBrainzRecording?, artist: String, album: String, title: String): String? {
        if (mb == null || (mb.releaseGroupId == null && mb.releaseId == null)) return null
        val albumCacheKey = artworkCacheManager.chaveDaCapa(artist, album, title)
        artworkCacheManager.getCachedAlbumArt(albumCacheKey)?.let { return it.absolutePath }
        val bytes = when {
            mb.releaseGroupId != null -> coverArtService.downloadAlbumArt(mb.releaseGroupId, mb.releaseId)
            // So tem releaseId: usa o endpoint de release direto.
            else -> coverArtService.downloadAlbumArt(mb.releaseId!!)
        }
        return bytes?.let { artworkCacheManager.saveToAlbumCache(albumCacheKey, it).absolutePath }
    }

    /** PASSO 3.5: capa do iTunes/Deezer quando o Cover Art Archive nao tem. */
    suspend fun capaDoFallback(artist: String, album: String, title: String, originalTitle: String?): String? {
        val albumCacheKey = artworkCacheManager.chaveDaCapa(artist, album, title)
        artworkCacheManager.getCachedAlbumArt(albumCacheKey)?.let {
            log("Capa encontrada no cache (Last.fm fallback): $albumCacheKey")
            return it.absolutePath
        }
        // "Rez Band - ..." no titulo do video: a banda pode ter esse nome no iTunes/Deezer
        // e outro no MusicBrainz/Discogs.
        val coverUrl = album.takeIf { it.isNotBlank() }
            ?.let { lastfmService.getAlbumCover(artist, it, listOfNotNull(LastfmService.artistaDoTitulo(originalTitle))) }
            ?: lastfmService.getTrackCover(artist, title)
        if (coverUrl == null) {
            log("Last.fm/fallback: nenhuma URL encontrada para $artist - $title")
            return null
        }
        log("Last.fm/fallback retornou URL: $coverUrl")
        return try {
            val conn = URL(coverUrl).openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) YTDown/1.0")
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.doInput = true
            conn.connect()
            val bytes = conn.inputStream.readBytes()
            if (bytes.isEmpty()) return null
            artworkCacheManager.saveToAlbumCache(albumCacheKey, bytes).absolutePath
                .also { log("Capa salva do Last.fm/fallback: ${bytes.size} bytes") }
        } catch (e: Exception) {
            LocalLogger.error("Erro ao baixar capa do fallback: ${e.message}", e, TAG_IMPORTACAO)
            null
        }
    }
}
