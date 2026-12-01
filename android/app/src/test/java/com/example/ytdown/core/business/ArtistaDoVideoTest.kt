package com.example.ytdown.core.business

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * O canal que subiu o video nao e o artista. Visto no aparelho: 38 faixas do
 * Fruto Sagrado gravadas como "David Carvalho", dono do canal, porque o video
 * avulso usava `artist ?: uploader` e nunca olhava o titulo.
 */
class ArtistaDoVideoTest {

    @Test
    fun `titulo Artista - Musica vence o canal de outra pessoa`() {
        assertEquals(
            "Fruto Sagrado",
            ArtistaDoVideo.decidir(null, "David Carvalho", "Fruto Sagrado - O Impossivel"),
        )
    }

    @Test
    fun `campo artist do YouTube Music vence tudo`() {
        assertEquals(
            "Scorpions",
            ArtistaDoVideo.decidir("Scorpions", "Fan Channel", "Live 1985 - Holiday"),
        )
    }

    @Test
    fun `texto null no campo artist nao conta`() {
        assertEquals(
            "Petra",
            ArtistaDoVideo.decidir("null", "Petra - Topic", "Jekyll & Hyde"),
        )
    }

    @Test
    fun `canal oficial com titulo Musica - Artista continua sendo o artista`() {
        // "Musica - Artista" e comum; se o canal e um dos lados, ele e o artista.
        assertEquals(
            "Racionais MC's",
            ArtistaDoVideo.decidir(null, "Racionais MC's", "Crime Vai e Vem - Racionais MC's"),
        )
    }

    @Test
    fun `sem separador no titulo fica o canal sem sufixo`() {
        assertEquals("Stryper", ArtistaDoVideo.decidir(null, "StryperVEVO", "To Hell With The Devil"))
    }

    @Test
    fun `sem nada conhecido devolve vazio`() {
        assertEquals("", ArtistaDoVideo.decidir(null, null, "Musica"))
    }
}
