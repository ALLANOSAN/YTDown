package com.example.ytdown.core.infrastructure.work

import org.junit.Assert.assertEquals
import org.junit.Test

/** Tarefa pausada sem internet volta sozinha; nao insiste para sempre. */
class DecisaoDaManutencaoTest {

    @Test
    fun `sem pendentes termina`() {
        assertEquals(DecisaoDaManutencao.Fim.CONCLUIR, DecisaoDaManutencao.aoTerminar(pendentes = 0, tentativa = 0))
    }

    @Test
    fun `com pendentes tenta de novo quando houver rede`() {
        assertEquals(DecisaoDaManutencao.Fim.TENTAR_DE_NOVO, DecisaoDaManutencao.aoTerminar(pendentes = 198, tentativa = 0))
    }

    @Test
    fun `depois do limite de tentativas desiste e mostra as pendentes`() {
        assertEquals(
            DecisaoDaManutencao.Fim.CONCLUIR,
            DecisaoDaManutencao.aoTerminar(pendentes = 198, tentativa = DecisaoDaManutencao.MAX_TENTATIVAS),
        )
    }
}
