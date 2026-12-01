package com.example.ytdown.core.business

import com.example.ytdown.services.BuscaDeGravacao

/**
 * Diz quando parar de bater num MusicBrainz que esta fora do ar.
 *
 * Medido em 2026-12-01: 503 por minutos seguidos. Cada busca esgota ~15 s de
 * retentativa, e as varreduras da biblioteca (700 faixas) viravam horas sem
 * conferir nada. Depois de [limite] buscas seguidas sem resposta, abre.
 * Qualquer resposta — inclusive "nao encontrada" — zera a contagem: faixa
 * desconhecida nao e sinal de servidor fora.
 */
class DisjuntorDoMusicBrainz(private val limite: Int = 3) {

    private var seguidas = 0

    val aberto: Boolean get() = seguidas >= limite

    fun registrar(busca: BuscaDeGravacao) {
        seguidas = if (busca is BuscaDeGravacao.SemResposta) seguidas + 1 else 0
    }
}
