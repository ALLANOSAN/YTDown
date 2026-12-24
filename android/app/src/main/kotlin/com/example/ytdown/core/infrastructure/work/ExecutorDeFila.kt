package com.example.ytdown.core.infrastructure.work

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import java.util.concurrent.atomic.AtomicInteger

/**
 * Roda os itens de uma fila com até [simultaneos] ao mesmo tempo: quando um termina, a vaga vai para
 * o próximo. Medido em 24/12 com o mesmo álbum de 10 faixas: o SnapTube, baixando várias juntas,
 * levou ~12 s; o app, uma por vez (~4 s cada), ~40 s.
 *
 * [reservar] tira o próximo item e já o marca como em andamento (é chamado sempre do mesmo laço,
 * então dois downloads nunca pegam o mesmo). Sem item mas com downloads rodando, espera
 * [esperaSemItemMs] e olha de novo: música adicionada no meio da fila também entra.
 */
class ExecutorDeFila(private val simultaneos: Int, private val esperaSemItemMs: Long = 500) {

    /** Processa a fila até esvaziar e devolve quantos itens rodaram. */
    suspend fun <T : Any> executar(reservar: suspend () -> T?, processar: suspend (T) -> Unit): Int = coroutineScope {
        val vagas = Semaphore(simultaneos)
        val ativos = AtomicInteger(0)
        var total = 0
        while (true) {
            vagas.acquire()
            val item = reservar()
            if (item == null) {
                vagas.release()
                if (ativos.get() == 0) break
                delay(esperaSemItemMs)
                continue
            }
            ativos.incrementAndGet()
            total++
            launch {
                try {
                    processar(item)
                } finally {
                    ativos.decrementAndGet()
                    vagas.release()
                }
            }
        }
        total
    }
}
