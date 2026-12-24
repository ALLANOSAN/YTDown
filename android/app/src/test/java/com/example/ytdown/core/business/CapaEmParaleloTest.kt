package com.example.ytdown.core.business

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A foto do artista levava ~1,5 s (medido no aparelho em 24/12/2026) e o lote só entrava na fila
 * depois dela. Agora a busca corre ao lado: quem enfileira só pega a capa se ela já chegou.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CapaEmParaleloTest {

    @Test
    fun `enfileirar nao espera a capa que ainda nao chegou`() = runTest {
        val nuncaChega = CompletableDeferred<String?>()
        val capa = CapaEmParalelo(backgroundScope) { nuncaChega.await() }
        runCurrent()

        // Não suspende: devolve na hora, sem capa, e o lote já pode ir para a fila.
        assertNull(capa.jaPronta())
    }

    @Test
    fun `capa que chegou antes de enfileirar vai direto no item`() = runTest {
        val capa = CapaEmParalelo(backgroundScope) { "https://capa/1.jpg" }
        runCurrent()

        assertEquals("https://capa/1.jpg", capa.jaPronta())
    }

    @Test
    fun `capa que chega depois e gravada nos itens ja enfileirados`() = runTest {
        val chegada = CompletableDeferred<String?>()
        val capa = CapaEmParalelo(backgroundScope) { chegada.await() }
        val gravados = mutableListOf<Pair<List<String>, String>>()

        assertNull(capa.jaPronta())
        capa.gravarQuandoChegar(backgroundScope, listOf("a", "b")) { ids, url -> gravados += ids to url }
        runCurrent()
        assertTrue("gravou antes de a capa chegar", gravados.isEmpty())

        chegada.complete("https://capa/2.jpg")
        runCurrent()
        assertEquals(listOf(listOf("a", "b") to "https://capa/2.jpg"), gravados)
    }

    @Test
    fun `sem capa ou com falha na busca nada e gravado`() = runTest {
        val gravados = mutableListOf<String>()
        val semCapa = CapaEmParalelo(backgroundScope) { null }
        val quebrada = CapaEmParalelo(backgroundScope) { error("iTunes fora do ar") }

        semCapa.gravarQuandoChegar(backgroundScope, listOf("a")) { _, url -> gravados += url }
        quebrada.gravarQuandoChegar(backgroundScope, listOf("b")) { _, url -> gravados += url }
        runCurrent()

        assertTrue(gravados.isEmpty())
        assertNull(quebrada.jaPronta())
    }

    @Test
    fun `lista vazia de itens nao grava`() = runTest {
        val gravados = mutableListOf<String>()
        val capa = CapaEmParalelo(backgroundScope) { "https://capa/3.jpg" }
        capa.gravarQuandoChegar(backgroundScope, emptyList()) { _, url -> gravados += url }
        runCurrent()
        assertTrue(gravados.isEmpty())
    }
}
