package com.example.ytdown.core.domain

/**
 * Resultado do enriquecimento de um arquivo (MusicBrainz + capa), chaveado
 * por caminho. Ja foi a tabela `songs`, que ninguem lia; hoje so existe para
 * o [com.example.ytdown.core.business.LibrarySync] copiar para o download.
 */
data class SongEntity(
    val path: String,
    
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
    val albumArtwork: String?,
    val artistArtwork: String?,
    val addedAt: Long = System.currentTimeMillis()
)