package com.example.ytdown.core.business

import com.example.ytdown.core.domain.AlbumName
import com.example.ytdown.core.domain.ArtistName
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.domain.FilePath
import com.example.ytdown.core.domain.MediaMetadata
import com.example.ytdown.core.domain.MediaTitle
import com.example.ytdown.core.infrastructure.persistence.DownloadDao
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Renomeacao em lote de artista e album. Morava no LibraryRepository e dependia de tres DAOs que
 * estas operacoes nao usam, o que tornava o comportamento inverificavel.
 */
@Singleton
class LibraryRenamer @Inject constructor(
    private val downloadDao: DownloadDao,
    private val tagRewriter: TagRewriter,
) {

    /** Atualiza o nome e a foto de um ARTISTA em todos os seus arquivos. */
    suspend fun updateArtistInBatch(oldName: String, newName: String, localPhotoPath: String?) {
        downloadDao.getAllDownloadsSync()
            .filter { it.artist?.equals(oldName, ignoreCase = true) == true }
            .forEach { track ->
                downloadDao.update(track.copy(artist = newName, artistArtPath = localPhotoPath ?: track.artistArtPath))
                // A foto e arte de ARTISTA: como artworkUrl ela entraria no APIC (a capa) de todas as
                // faixas do artista de uma vez. `null` = "nao mexe na capa" para o Mutagen.
                regravar(track, newName, track.album.orEmpty(), artworkUrl = null)
            }
    }

    /** Atualiza o nome e a foto de um ÁLBUM em todos os seus arquivos, sem mexer no ARTISTA. */
    suspend fun updateAlbumInBatch(
        artist: String? = null,
        oldAlbum: String,
        newAlbum: String,
        localPhotoPath: String?,
    ) {
        downloadDao.getAllDownloadsSync()
            .filter {
                it.album?.equals(oldAlbum, ignoreCase = true) == true &&
                    (artist.isNullOrBlank() || it.artist?.equals(artist, ignoreCase = true) == true)
            }
            .forEach { track ->
                downloadDao.update(track.copy(album = newAlbum, albumArtPath = localPhotoPath ?: track.albumArtPath))
                regravar(track, track.artist.orEmpty(), newAlbum, artworkUrl = localPhotoPath)
            }
    }

    /** Regrava a tag física no arquivo (com a imagem da galeria, se houver). */
    private suspend fun regravar(track: DownloadItemEntity, artista: String, album: String, artworkUrl: String?) {
        tagRewriter.reescrever(
            path = FilePath(track.exportedPath?.takeIf { it.isNotBlank() } ?: track.outputPath),
            metadata = MediaMetadata(MediaTitle(track.title), ArtistName(artista), AlbumName(album)),
            exportedPath = track.exportedPath,
            artworkUrl = artworkUrl,
        )
    }
}
