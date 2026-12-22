package com.example.ytdown.core.infrastructure.work

/** Tarefa que termina com pendentes (sem internet/MusicBrainz) volta sozinha com espera crescente, até um limite. */
object DecisaoDaManutencao {

    enum class Fim { CONCLUIR, TENTAR_DE_NOVO }

    /** Com espera exponencial a partir de 1 min, ~12 tentativas cobrem um dia. */
    const val MAX_TENTATIVAS = 12

    fun aoTerminar(pendentes: Int, tentativa: Int): Fim =
        if (pendentes > 0 && tentativa < MAX_TENTATIVAS) Fim.TENTAR_DE_NOVO else Fim.CONCLUIR
}
