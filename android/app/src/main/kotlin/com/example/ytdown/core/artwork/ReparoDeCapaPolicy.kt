package com.example.ytdown.core.artwork

import com.example.ytdown.utils.MetadataUtils

/** O que a varredura de reparo precisa fazer com a capa de um item. */
enum class AcaoDeReparo {
    /** Capa confere com o album de origem: nao mexer. */
    NADA,

    /** Sem capa: buscar. */
    BUSCAR,

    /** Capa e de outro album (tipicamente coletanea): trocar. */
    REESCREVER,

    /** MusicBrainz nao respondeu: sem base para decidir. */
    SEM_FONTE,
}

object ReparoDeCapaPolicy {

    /**
     * Ter capa nao e ter a certa: o codigo antigo gravava `releases[0]` (coletanea). Album do
     * MusicBrainz diferente do gravado quer dizer capa de outro lancamento, a trocar.
     */
    fun decidir(albumAtual: String?, albumDoMusicBrainz: String?, temCapa: Boolean): AcaoDeReparo = when {
        // Silencio da API (rate limit) nao e informacao: decidir com ele mexeria em item desconhecido.
        albumDoMusicBrainz.isNullOrBlank() -> AcaoDeReparo.SEM_FONTE
        MetadataUtils.normalizeForMatch(albumDoMusicBrainz) != MetadataUtils.normalizeForMatch(albumAtual.orEmpty()) ->
            AcaoDeReparo.REESCREVER
        temCapa -> AcaoDeReparo.NADA
        else -> AcaoDeReparo.BUSCAR
    }
}
