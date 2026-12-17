package com.example.ytdown.core.infrastructure.work

import androidx.work.WorkInfo

/**
 * O que a tela de Configuracoes mostra a partir da fila de manutencao
 * ([ManutencaoWorker.FILA]): Reparar Tags, Capas, Recuperar e Renomear.
 *
 * Elas rodam no WorkManager para seguir com o app fechado. Ao reabrir, a tela
 * reencontra pela fila a que ainda roda — ou o resultado da ultima.
 */
object AcompanhamentoDaManutencao {

    data class Tarefa(val estado: WorkInfo.State, val progresso: Float?, val mensagem: String?)

    data class Tela(val rodando: Boolean, val progresso: Float, val mensagem: String?)

    fun tela(tarefas: List<Tarefa>, atual: Tela): Tela {
        tarefas.lastOrNull { it.estado == WorkInfo.State.RUNNING }?.let { rodando ->
            return atual.copy(
                rodando = true,
                progresso = rodando.progresso ?: atual.progresso,
                mensagem = rodando.mensagem ?: atual.mensagem,
            )
        }
        // Na fila esperando a vez: os botoes continuam travados.
        if (tarefas.any { it.estado == WorkInfo.State.ENQUEUED || it.estado == WorkInfo.State.BLOCKED }) {
            return atual.copy(rodando = true)
        }
        val ultima = tarefas.lastOrNull() ?: return atual
        val mensagem = if (ultima.estado == WorkInfo.State.CANCELLED) "Tarefa cancelada" else ultima.mensagem ?: atual.mensagem
        return atual.copy(rodando = false, mensagem = mensagem)
    }
}
