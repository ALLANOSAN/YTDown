package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.media.MediaImportProcessor
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.CandidatoDeAlbum
import com.example.ytdown.services.MusicBrainzService
import java.io.File
import javax.inject.Inject

class FonteDeCandidatosMusicBrainz @Inject constructor(
    private val musicBrainz: MusicBrainzService,
) : FonteDeCandidatos {
    override suspend fun candidatos(title: String, artist: String) =
        musicBrainz.buscarCandidatos(title, artist)

    override suspend fun gravacao(candidato: CandidatoDeAlbum) =
        musicBrainz.gravacaoDoCandidato(candidato)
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
