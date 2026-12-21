package com.example.ytdown.core.infrastructure.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O que o download entrega ao trabalho de metadados, que agora roda depois.
 *
 * Medido no aparelho (playlist de 10): baixar levava ~4 s por musica e a
 * busca de album/capa 10-42 s, e a proxima musica esperava essa busca. O
 * download agora so baixa e exporta; o resto vai para a fila de manutencao
 * com estes dados.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PedidoDeEnriquecimentoTest {

    @Test
    fun `ida e volta pelos dados do WorkManager`() {
        val pedido = PedidoDeEnriquecimento.de(
            downloadId = "abc", arquivo = "content://media/external/audio/media/42",
            titulo = "Rez Band - The Main Event (HQ)", artista = "Resurrection Band", album = "Colours",
        )

        assertEquals(pedido, PedidoDeEnriquecimento.ler(pedido.dados()))
    }

    @Test
    fun `artista sentinela nao vai como artista conhecido`() {
        val pedido = PedidoDeEnriquecimento.de("abc", "content://x", "Faixa", artista = "Unknown", album = "")
        assertNull(pedido.artista)
    }

    @Test
    fun `album sentinela ou vazio nao vai como album conhecido`() {
        for (album in listOf("", "Unknown Album", "YTDown", "Desconhecido")) {
            assertNull(album, PedidoDeEnriquecimento.de("abc", "content://x", "Faixa", "Petra", album).album)
        }
    }

    @Test
    fun `canal do YouTube vira o nome do artista`() {
        assertEquals("Petra", PedidoDeEnriquecimento.de("abc", "content://x", "Faixa", "Petra - Topic", null).artista)
    }

    @Test
    fun `dados sem id ou arquivo nao viram pedido`() {
        assertNull(PedidoDeEnriquecimento.ler(androidx.work.workDataOf("titulo" to "x")))
    }
}
