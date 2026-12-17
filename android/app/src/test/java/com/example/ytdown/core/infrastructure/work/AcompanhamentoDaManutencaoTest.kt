package com.example.ytdown.core.infrastructure.work

import androidx.work.WorkInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O que a tela de Configuracoes mostra a partir da fila de manutencao.
 *
 * Reparar, Capas, Recuperar e Renomear rodam no WorkManager para seguir com o
 * app fechado; ao reabrir, a tela reencontra a tarefa pela fila. Antes elas
 * rodavam no viewModelScope e morriam quando o Android fechava o app.
 */
class AcompanhamentoDaManutencaoTest {

    private val parada = AcompanhamentoDaManutencao.Tela(rodando = false, progresso = 0f, mensagem = null)
    private fun info(estado: WorkInfo.State, progresso: Float? = null, mensagem: String? = null) =
        AcompanhamentoDaManutencao.Tarefa(estado, progresso, mensagem)

    @Test
    fun `tarefa rodando mostra progresso e mensagem dela`() {
        val tela = AcompanhamentoDaManutencao.tela(
            listOf(info(WorkInfo.State.RUNNING, 0.4f, "Processando: Blackout")), parada,
        )

        assertTrue(tela.rodando)
        assertEquals(0.4f, tela.progresso)
        assertEquals("Processando: Blackout", tela.mensagem)
    }

    @Test
    fun `tarefa na fila esperando a vez ainda conta como rodando`() {
        val tela = AcompanhamentoDaManutencao.tela(
            listOf(info(WorkInfo.State.SUCCEEDED, mensagem = "Reparo ok"), info(WorkInfo.State.ENQUEUED)), parada,
        )

        assertTrue("botoes tem que ficar travados enquanto ha tarefa na fila", tela.rodando)
    }

    @Test
    fun `rodando vence a que espera na fila`() {
        val tela = AcompanhamentoDaManutencao.tela(
            listOf(info(WorkInfo.State.BLOCKED), info(WorkInfo.State.RUNNING, 0.9f, "Capas: 90%")), parada,
        )

        assertEquals("Capas: 90%", tela.mensagem)
    }

    @Test
    fun `fila vazia de pendentes mostra o resultado da ultima`() {
        val tela = AcompanhamentoDaManutencao.tela(
            listOf(info(WorkInfo.State.SUCCEEDED, mensagem = "Reparo ok"), info(WorkInfo.State.FAILED, mensagem = "Renomeação falhou: x")),
            parada.copy(rodando = true),
        )

        assertFalse(tela.rodando)
        assertEquals("Renomeação falhou: x", tela.mensagem)
    }

    @Test
    fun `cancelada destrava a tela e diz que foi cancelada`() {
        val tela = AcompanhamentoDaManutencao.tela(listOf(info(WorkInfo.State.CANCELLED)), parada.copy(rodando = true))

        assertFalse(tela.rodando)
        assertEquals("Tarefa cancelada", tela.mensagem)
    }

    @Test
    fun `sem nada na fila a tela fica como estava`() {
        val atual = parada.copy(mensagem = "yt-dlp está atualizado")
        assertEquals(atual, AcompanhamentoDaManutencao.tela(emptyList(), atual))
    }

    @Test
    fun `progresso que nao veio mantem o anterior`() {
        val tela = AcompanhamentoDaManutencao.tela(
            listOf(info(WorkInfo.State.RUNNING, progresso = null, mensagem = null)),
            parada.copy(progresso = 0.3f, mensagem = "Processando: X"),
        )

        assertEquals(0.3f, tela.progresso)
        assertEquals("Processando: X", tela.mensagem)
    }
}
