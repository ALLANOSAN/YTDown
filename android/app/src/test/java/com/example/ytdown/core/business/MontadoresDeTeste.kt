package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.metadata.model.MusicBrainzRecording

/** Faixa ja baixada ("completed", 100%); so o que importa ao caso vem por parametro. */
internal fun faixaConcluida(
    id: String,
    title: String,
    outputPath: String,
    url: String = "",
    artist: String? = null,
    album: String? = null,
    albumArtPath: String? = null,
    artistArtPath: String? = null,
    exportedPath: String? = null,
) = DownloadItemEntity(
    id = id, url = url, title = title, outputPath = outputPath, status = "completed", progress = 1.0,
    artist = artist, album = album, albumArtPath = albumArtPath, artistArtPath = artistArtPath,
    exportedPath = exportedPath,
)

/** Gravacao do MusicBrainz; os IDs ficam nulos quando o caso nao precisa deles. */
internal fun gravacao(
    title: String,
    artist: String,
    album: String,
    releaseId: String? = null,
    releaseGroupId: String? = null,
    artistId: String? = null,
) = MusicBrainzRecording(
    title = title, artist = artist, album = album,
    releaseId = releaseId, releaseGroupId = releaseGroupId, artistId = artistId,
)

/** Biblioteca em memoria: [itens] devolve sempre a mesma [lista]; [atualizar] so anota. */
internal class BibliotecaFake(val lista: List<DownloadItemEntity>) : BibliotecaDeAudio {
    val atualizados = mutableListOf<DownloadItemEntity>()
    override suspend fun itens() = lista
    override suspend fun atualizar(item: DownloadItemEntity) {
        atualizados.add(item)
    }
}

/** Anota cada chamada; [completarArtistaDoAlbum] responde [completa] (a interface responde false). */
internal class EnriquecedorFake(private val completa: Boolean = true) : EnriquecedorDeItem {
    val titulos = mutableListOf<String?>()
    val artistas = mutableListOf<String?>()
    val chamadas = mutableListOf<Pair<String, String?>>()
    val completados = mutableListOf<String>()

    override suspend fun enriquecer(audioPath: String, title: String?, artist: String?, album: String?, downloadId: String?) {
        titulos.add(title)
        artistas.add(artist)
        chamadas.add(audioPath to downloadId)
    }

    override suspend fun completarArtistaDoAlbum(audioPath: String, gravacao: MusicBrainzRecording?): Boolean {
        completados.add(audioPath)
        return completa
    }
}
