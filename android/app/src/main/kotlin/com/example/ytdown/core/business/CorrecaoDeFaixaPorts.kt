package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.CandidatoDeAlbum

/**
 * Portas da correcao de uma faixa. Mesmo motivo das de ArtworkPorts: a
 * implementacao real chama o MusicBrainz e o Chaquopy, que nao rodam em
 * teste de unidade.
 */
interface FonteDeCandidatos {
    /** Opcoes de album; `null` quando o MusicBrainz nao respondeu. */
    suspend fun candidatos(title: String, artist: String): List<CandidatoDeAlbum>?

    /** O lancamento escolhido com numero de faixa e disco. */
    suspend fun gravacao(candidato: CandidatoDeAlbum): MusicBrainzRecording
}

interface AplicadorDeCandidato {
    /** Grava tags e capa do lancamento na faixa. `false` se nao alcancou o arquivo. */
    suspend fun aplicar(item: DownloadItemEntity, gravacao: MusicBrainzRecording): Boolean
}
