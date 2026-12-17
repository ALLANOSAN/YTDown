package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.media.MediaImportProcessor
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.CandidatoDeAlbum
import com.example.ytdown.services.DiscogsService
import com.example.ytdown.services.MusicBrainzService
import com.example.ytdown.services.TipoDeLancamento
import com.example.ytdown.utils.MetadataUtils
import java.io.File
import javax.inject.Inject

/**
 * Opcoes de album: MusicBrainz primeiro; quando ele nao tem a faixa ou nao
 * responde, as do Discogs. Antes a tela dizia "nao existe" so porque o
 * MusicBrainz nao tinha ("The Death Of The Dying", Resurrection Band, que o
 * Discogs acha em "Awaiting Your Reply").
 */
class FonteDeCandidatosMusicBrainz @Inject constructor(
    private val musicBrainz: MusicBrainzService,
    private val discogs: DiscogsService,
) : FonteDeCandidatos {
    override suspend fun candidatos(title: String, artist: String): List<CandidatoDeAlbum>? {
        val doMusicBrainz = musicBrainz.buscarCandidatos(title, artist)
        if (!doMusicBrainz.isNullOrEmpty()) return doMusicBrainz
        val doDiscogs = discogs.albuns(MetadataUtils.tituloParaBusca(title), artist)
        if (!doDiscogs.isNullOrEmpty()) {
            return doDiscogs.mapIndexed { i, album ->
                CandidatoDeAlbum(
                    recordingId = "",
                    // Chave da lista na tela: precisa ser unica.
                    releaseId = "discogs:${album.album}:${album.ano.orEmpty()}",
                    releaseGroupId = null,
                    titulo = MetadataUtils.tituloParaBusca(title),
                    artista = album.artista,
                    artistaId = null,
                    album = album.album,
                    ano = album.ano,
                    tipo = TipoDeLancamento.ALBUM,
                    sugerido = i == 0,
                    daDiscogs = true,
                )
            }
        }
        // Nenhum dos dois respondeu: a tela pede para tentar de novo.
        if (doMusicBrainz == null && doDiscogs == null) return null
        return emptyList()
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
 * Grava o lancamento escolhido pelo pipeline completo do MediaImportProcessor
 * (capa do Cover Art Archive pelo release-group, Mutagen, banco), so que sem
 * a busca: o disco ja foi decidido pelo usuario.
 */
class AplicadorViaImportProcessor @Inject constructor(
    private val processor: MediaImportProcessor,
) : AplicadorDeCandidato {
    override suspend fun aplicar(item: DownloadItemEntity, gravacao: MusicBrainzRecording): Boolean {
        val caminho = when (
            val alvo = RepairTarget.resolver(item.outputPath, item.exportedPath) {
                // isFile: download exportado guarda a PASTA em outputPath.
                it.startsWith("content://") || File(it).isFile
            }
        ) {
            is RepairTarget.Arquivo -> alvo.path
            RepairTarget.Saf -> item.exportedPath?.takeIf { it.startsWith("content://") } ?: item.outputPath
            RepairTarget.SemArquivo -> return false
        }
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
