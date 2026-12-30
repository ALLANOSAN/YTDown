package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.media.MediaImportProcessor
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.*
import com.example.ytdown.utils.MetadataUtils
import javax.inject.Inject

/**
 * Opcoes de album: MusicBrainz primeiro e, se ele nao tem ou nao responde, o Discogs. A tela dizia
 * "nao existe" para "The Death Of The Dying" (Resurrection Band), que o Discogs acha.
 */
class FonteDeCandidatosMusicBrainz @Inject constructor(
    private val musicBrainz: MusicBrainzService,
    private val discogs: DiscogsService,
) : FonteDeCandidatos {
    override suspend fun candidatos(title: String, artist: String): List<CandidatoDeAlbum>? {
        // As duas fontes sempre: um resultado so do MusicBrainz escondia o disco
        // que existe apenas no Discogs.
        val doMusicBrainz = musicBrainz.buscarCandidatos(title, artist)
        val titulo = MetadataUtils.tituloParaBusca(title)
        val doDiscogs = discogs.opcoes(MetadataUtils.semMarcaDeAoVivo(titulo), artist)
        val jaListados = doMusicBrainz.orEmpty().map { MetadataUtils.normalizeForMatch(it.album) }.toSet()
        val extras = doDiscogs.orEmpty()
            .filter { MetadataUtils.normalizeForMatch(it.album) !in jaListados }
            .mapIndexed { i, album ->
                CandidatoDeAlbum(
                    recordingId = "",
                    // Chave da lista na tela: precisa ser unica.
                    releaseId = "discogs:${album.album}:${album.ano.orEmpty()}",
                    releaseGroupId = null,
                    titulo = titulo,
                    artista = album.artista,
                    artistaId = null,
                    album = album.album,
                    ano = album.ano,
                    tipo = album.tipo,
                    sugerido = i == 0 && doMusicBrainz.isNullOrEmpty(),
                    daDiscogs = true,
                )
            }
        val todos = doMusicBrainz.orEmpty() + extras
        // Nada achado e alguem nao respondeu: a tela pede para tentar de novo.
        return if (todos.isEmpty() && doMusicBrainz == null && doDiscogs == null) null else todos
    }

    override suspend fun gravacao(candidato: CandidatoDeAlbum): MusicBrainzRecording =
        if (candidato.daDiscogs) {
            MusicBrainzRecording(
                title = candidato.titulo,
                artist = candidato.artista,
                album = candidato.album,
                releaseId = null,
                artistId = null,
                year = candidato.ano,
            )
        } else {
            musicBrainz.gravacaoDoCandidato(candidato)
        }
}

/**
 * Grava o lancamento escolhido pelo pipeline completo do MediaImportProcessor (capa pelo
 * release-group, Mutagen, banco), so que sem a busca: o disco ja foi decidido pelo usuario.
 */
class AplicadorViaImportProcessor @Inject constructor(
    private val processor: MediaImportProcessor,
) : AplicadorDeCandidato {
    override suspend fun aplicar(item: DownloadItemEntity, gravacao: MusicBrainzRecording): Boolean {
        val caminho = RepairTarget.caminhoParaEnriquecer(item) ?: return false
        processor.process(
            audioPath = caminho,
            originalTitle = gravacao.title,
            knownArtist = gravacao.artist,
            knownAlbum = gravacao.album,
            forceEnrichment = true,
            downloadId = item.id,
            escolhido = gravacao,
        )
        return true
    }
}
