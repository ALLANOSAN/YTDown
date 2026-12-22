package com.example.ytdown.core.business

import com.example.ytdown.services.BuscaDeGravacao

/**
 * Quando parar de bater num MusicBrainz fora do ar (2026-12-01: 503 por minutos; ~15 s de retentativa
 * por busca, 700 faixas viravam horas). Abre apos [limite] buscas seguidas sem resposta; qualquer
 * resposta, inclusive "nao encontrada", zera a contagem.
 */
class DisjuntorDoMusicBrainz(private val limite: Int = 3) {
    private var seguidas = 0

    val aberto: Boolean get() = seguidas >= limite

    fun registrar(busca: BuscaDeGravacao) {
        seguidas = if (busca is BuscaDeGravacao.SemResposta) seguidas + 1 else 0
    }
}
