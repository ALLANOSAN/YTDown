package com.example.ytdown.core.infrastructure.work

/** O que a fila de downloads faz com a notificação de cada música (o NotificationHelper no app). */
interface PainelDeMusicas {
    /** Em andamento ("ongoing": o usuário não consegue dispensar). */
    fun progresso(id: String, titulo: String, progresso: Int)

    /** Concluído ou falhou; esta o usuário dispensa. */
    fun final(id: String, titulo: String, ok: Boolean)

    fun cancelar(id: String)
}

/**
 * Regras da notificação por música, sem Android. Tudo sob o mesmo lock, porque o progresso chega
 * por coroutines atrasadas enquanto outra thread grava o status final:
 *
 * - progresso só pinta música ainda ativa: depois do final, um progresso atrasado repintava
 *   "concluído" como "45%" (e "ongoing", sem poder dispensar);
 * - música largada sem final (worker parado pelo WorkManager quando a rede cai) tem a notificação
 *   cancelada, senão ficava presa na barra até o processo morrer.
 */
class NotificacoesDaFila(private val painel: PainelDeMusicas) {

    private val ativas = mutableSetOf<String>()

    @Synchronized
    fun comecar(id: String, titulo: String) {
        ativas += id
        painel.progresso(id, titulo, 0)
    }

    @Synchronized
    fun ativa(id: String): Boolean = id in ativas

    @Synchronized
    fun progresso(id: String, titulo: String, progresso: Int) {
        if (id in ativas) painel.progresso(id, titulo, progresso)
    }

    @Synchronized
    fun terminar(id: String, titulo: String, ok: Boolean) {
        ativas -= id
        painel.final(id, titulo, ok)
    }

    /** Fim do processamento do item: se não chegou ao status final, a notificação some. */
    @Synchronized
    fun largar(id: String) {
        if (ativas.remove(id)) painel.cancelar(id)
    }

    /** Fim do worker: cancela as que sobraram em andamento. */
    @Synchronized
    fun largarTodas() {
        ativas.forEach { painel.cancelar(it) }
        ativas.clear()
    }
}
