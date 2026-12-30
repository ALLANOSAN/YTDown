package com.example.ytdown.core.infrastructure.work

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Downloads em paralelo, como o SnapTube: medido em 24/12, ele baixou as 10 faixas de um album em
 * ~12 s, varias ao mesmo tempo; o app baixava uma por vez (~4 s cada, ~40 s no total).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ExecutorDeFilaTest {

    /** Fila falsa: reservar tira o proximo; conta quantos rodam juntos no pico. */
    private class Fila(itens: List<Int>) {
        val pendentes = ArrayDeque(itens)
        val feitos = mutableListOf<Int>()
        var rodando = 0
        var pico = 0
        suspend fun reservar(): Int? = pendentes.removeFirstOrNull()
        suspend fun processar(i: Int) {
            rodando++
            pico = maxOf(pico, rodando)
            delay(1000)
            feitos.add(i)
            rodando--
        }
    }

    @Test
    fun `roda ate N ao mesmo tempo e processa todos uma vez`() = runTest {
        val fila = Fila((1..10).toList())

        val total = ExecutorDeFila(simultaneos = 3).executar(fila::reservar, fila::processar)

        assertEquals(10, total)
        assertEquals((1..10).toList(), fila.feitos.sorted())
        assertEquals(3, fila.pico)
        // 10 itens de 1 s, 3 por vez: 4 levas (3+3+3+1), nao 10 s em fila.
        assertTrue("levou ${currentTime} ms", currentTime < 5000)
    }

    @Test
    fun `item que entra no meio tambem e baixado`() = runTest {
        val fila = Fila(listOf(1, 2))
        val executor = ExecutorDeFila(simultaneos = 3, esperaSemItemMs = 200)

        val total = executor.executar(
            reservar = {
                // Usuario manda mais uma musica enquanto as duas primeiras baixam.
                if (fila.feitos.isEmpty() && fila.pendentes.isEmpty() && fila.rodando == 2) fila.pendentes.add(3)
                fila.reservar()
            },
            processar = fila::processar,
        )

        assertEquals(3, total)
        assertEquals(listOf(1, 2, 3), fila.feitos.sorted())
    }

    @Test
    fun `fila vazia termina na hora`() = runTest {
        assertEquals(0, ExecutorDeFila(simultaneos = 3).executar({ null }) { })
    }

    @Test
    fun `um com 1 vaga e a fila de antes`() = runTest {
        val fila = Fila((1..3).toList())

        ExecutorDeFila(simultaneos = 1).executar(fila::reservar, fila::processar)

        assertEquals(1, fila.pico)
        assertEquals(listOf(1, 2, 3), fila.feitos)
    }
}
