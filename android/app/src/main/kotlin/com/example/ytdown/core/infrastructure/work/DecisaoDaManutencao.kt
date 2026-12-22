package com.example.ytdown.core.infrastructure.work

/**
 * O que fazer quando uma tarefa de manutencao termina com faixas pendentes
 * (sem internet ou MusicBrainz fora do ar): voltar sozinha mais tarde, com
 * espera crescente do WorkManager, ate um limite — depois mostra as pendentes.
 */
object DecisaoDaManutencao {

    enum class Fim { CONCLUIR, TENTAR_DE_NOVO }

    /** Com espera exponencial a partir de 1 min, ~12 tentativas cobrem um dia. */
    const val MAX_TENTATIVAS = 12

    fun aoTerminar(pendentes: Int, tentativa: Int): Fim =
        if (pendentes > 0 && tentativa < MAX_TENTATIVAS) Fim.TENTAR_DE_NOVO else Fim.CONCLUIR
}
