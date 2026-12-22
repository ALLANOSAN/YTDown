package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.domain.SongEntity
import com.example.ytdown.utils.MetadataUtils

/**
 * Ponte entre o enrichment (SongEntity) e o que a biblioteca mostra (DownloadItemEntity). Eram três
 * cópias (scanner, DownloadWorker, MetadataRepairer) que gravavam campo vazio por cima de dado bom.
 */
object LibrarySync {

    /** Campo vazio ou sentinela do enrichment nunca sobrescreve o que já existe. */
    fun merge(download: DownloadItemEntity, song: SongEntity): DownloadItemEntity =
        download.copy(
            title = conhecido(song.title) ?: download.title,
            artist = conhecido(song.artist) ?: download.artist,
            album = conhecido(song.album) ?: download.album,
            albumArtPath = song.albumArtwork ?: download.albumArtPath,
            artistArtPath = song.artistArtwork ?: download.artistArtPath,
        )

    private fun conhecido(valor: String?) = valor?.takeUnless { MetadataUtils.isUnknownMetadata(it) }
}
