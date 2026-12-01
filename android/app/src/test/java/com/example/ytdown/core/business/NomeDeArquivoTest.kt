package com.example.ytdown.core.business

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Nomes vistos no aparelho: "Petra - YTDown - Creed.m4a", "null - YTDown -
 * Petra - Creed.m4a", "Petra - Beyond Belief - Petra - Love.m4a". O nome era
 * "artista - album - titulo" montado sem filtrar sentinela, e o titulo do
 * YouTube ja trazia "Artista - " na frente.
 */
class NomeDeArquivoTest {

    @Test
    fun `nome canonico e Artista - Titulo`() {
        assertEquals("Petra - Creed", NomeDeArquivo.canonico("Petra", "Creed"))
    }

    @Test
    fun `sentinela YTDown some do titulo`() {
        assertEquals("Petra - Creed", NomeDeArquivo.canonico("Petra", "YTDown - Petra - Creed"))
    }

    @Test
    fun `artista null nao vira texto no nome`() {
        assertEquals("Petra - Creed", NomeDeArquivo.canonico("null", "YTDown - Petra - Creed"))
    }

    @Test
    fun `artista repetido no titulo nao duplica`() {
        assertEquals(
            "Fruto Sagrado - O Impossivel",
            NomeDeArquivo.canonico("Fruto Sagrado", "FRUTO SAGRADO - O Impossivel"),
        )
    }

    @Test
    fun `sem artista fica so o titulo`() {
        assertEquals("Creed", NomeDeArquivo.canonico(null, "Creed"))
    }

    @Test
    fun `sem nada aproveitavel devolve vazio`() {
        assertEquals("", NomeDeArquivo.canonico("YTDown", "null"))
    }

    @Test
    fun `caracteres proibidos viram underscore`() {
        assertEquals("AC_DC - Back_ In Black_", NomeDeArquivo.canonico("AC/DC", "Back: In Black?"))
    }

    @Test
    fun `nome comprido e cortado`() {
        val nome = NomeDeArquivo.canonico("Banda", "x".repeat(300))
        assertTrue("tamanho ${nome.length}", nome.length <= NomeDeArquivo.TAMANHO_MAXIMO)
        assertTrue(nome.startsWith("Banda - x"))
    }

    @Test
    fun `nome livre fica sem sufixo`() {
        assertEquals("Petra - Creed.m4a", NomeDeArquivo.livre("Petra - Creed", "m4a", setOf("Outro.m4a")))
    }

    @Test
    fun `nome ocupado ganha sufixo em vez de sobrescrever`() {
        assertEquals(
            "Petra - Creed (3).m4a",
            NomeDeArquivo.livre("Petra - Creed", "m4a", setOf("petra - creed.m4a", "Petra - Creed (2).m4a")),
        )
    }

    @Test
    fun `sem extensao nao poe ponto no fim`() {
        assertEquals("Petra - Creed", NomeDeArquivo.livre("Petra - Creed", "", emptySet()))
    }
}
