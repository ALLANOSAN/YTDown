package com.example.ytdown.core.infrastructure.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Notificação por música: some quando o worker é parado no meio (rede caiu) e nunca volta a
 * "em andamento" depois do status final, mesmo com a atualização de progresso atrasada.
 */
class NotificacoesDaFilaTest {

    private class PainelFake : PainelDeMusicas {
        val eventos = mutableListOf<String>()
        override fun progresso(id: String, titulo: String, progresso: Int) {
            eventos += "progresso:$id:$progresso"
        }

        override fun final(id: String, titulo: String, ok: Boolean) {
            eventos += "final:$id:$ok"
        }

        override fun cancelar(id: String) {
            eventos += "cancelar:$id"
        }
    }

    private val painel = PainelFake()
    private val fila = NotificacoesDaFila(painel)

    @Test
    fun `progresso atrasado depois do status final nao repinta em andamento`() {
        fila.comecar("a", "Musica A")
        fila.terminar("a", "Musica A", ok = true)

        fila.progresso("a", "Musica A", 45)
        fila.largar("a")

        assertEquals(listOf("progresso:a:0", "final:a:true"), painel.eventos)
        assertFalse(fila.ativa("a"))
    }

    @Test
    fun `item largado sem status final tem a notificacao cancelada`() {
        fila.comecar("a", "Musica A")
        fila.progresso("a", "Musica A", 45)

        fila.largar("a")
        fila.progresso("a", "Musica A", 50)

        assertEquals(listOf("progresso:a:0", "progresso:a:45", "cancelar:a"), painel.eventos)
    }

    @Test
    fun `fim do worker cancela so as que ainda estao em andamento`() {
        fila.comecar("a", "Musica A")
        fila.comecar("b", "Musica B")
        fila.terminar("b", "Musica B", ok = false)
        painel.eventos.clear()

        fila.largarTodas()

        assertEquals(listOf("cancelar:a"), painel.eventos)
        assertFalse(fila.ativa("a"))
    }

    @Test
    fun `ativa so entre comecar e o fim`() {
        assertFalse(fila.ativa("a"))
        fila.comecar("a", "Musica A")
        assertTrue(fila.ativa("a"))
        fila.terminar("a", "Musica A", ok = true)
        assertFalse(fila.ativa("a"))
    }
}
