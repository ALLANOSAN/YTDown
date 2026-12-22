package com.example.ytdown.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Visto no aparelho (21/12/2026): 10 faixas ficaram como "Rez Band - The Main
 * Event (HQ)". O "(HQ)" e marcacao do video, e "Rez Band" e outro nome da
 * Resurrection Band (variacao registrada no Discogs) — nenhum dos dois e
 * parte do nome da musica.
 */
class TituloDeVideoTest {

    @Test
    fun `marcacao de video sai do titulo salvo`() {
        assertEquals("The Main Event", MetadataUtils.cleanFilenameTitle("The Main Event (HQ)"))
        assertEquals("Numb", MetadataUtils.cleanFilenameTitle("Numb [HD]"))
        assertEquals("Numb", MetadataUtils.cleanFilenameTitle("Numb (Official Music Video)"))
        assertEquals("Numb", MetadataUtils.cleanFilenameTitle("Numb (Lyric Video)"))
        assertEquals("Numb", MetadataUtils.cleanFilenameTitle("Numb (Official Audio)"))
    }

    @Test
    fun `o que diz qual gravacao e fica`() {
        assertEquals("Numb (Live)", MetadataUtils.cleanFilenameTitle("Numb (Live)"))
        assertEquals("Numb (Remastered 2011)", MetadataUtils.cleanFilenameTitle("Numb (Remastered 2011)"))
        assertEquals("Song (2011)", MetadataUtils.cleanFilenameTitle("Song (2011)"))
        assertEquals("Numb (Album Version)", MetadataUtils.cleanFilenameTitle("Numb (Album Version)"))
    }

    @Test
    fun `titulo com marcacao de video pede reparo`() {
        assertTrue(MetadataUtils.needsMetadataRepair("The Main Event (HQ)", "Resurrection Band", "Colours", hasArtwork = true))
    }

    @Test
    fun `prefixo com outro nome da banda sai`() {
        assertEquals(
            "The Main Event",
            MetadataUtils.tituloSemPrefixos("Rez Band - The Main Event", "Resurrection Band", "Between Heaven n Hell", listOf("REZ", "Rez Band")),
        )
    }

    @Test
    fun `sem saber o outro nome o prefixo fica`() {
        assertEquals(
            "Rez Band - The Main Event",
            MetadataUtils.tituloSemPrefixos("Rez Band - The Main Event", "Resurrection Band", "Between Heaven n Hell"),
        )
    }

    @Test
    fun `variacao generica nao corta nome de musica`() {
        assertEquals(
            "Band - Of Gold",
            MetadataUtils.tituloSemPrefixos("Band - Of Gold", "Resurrection Band", null, listOf("Band", "The Band")),
        )
    }
}
