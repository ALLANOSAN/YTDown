package com.example.ytdown.services

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Visto no aparelho (21/12/2026): o album "Between Heaven 'n Hell" ficou sem
 * capa. O Discogs deu o artista como "Resurrection Band"; o Deezer tem o disco
 * como "Rez Band", e a regra de artista identico ([CapaAlternativaArtistaTest])
 * descartou. O titulo do video ("Rez Band - The Main Event (HQ)") prova que e a
 * mesma banda — vale esse nome, mas so com o titulo do album batendo.
 */
class CapaPeloNomeNoTituloTest {

    private val deezer = JsonParser.parseString(
        """{"data": [
          {"title": "Between Heaven 'N Hell", "artist": {"name": "Rez Band"}, "cover_big": "https://d/bhnh.jpg"}
        ]}"""
    ).asJsonObject

    private val itunes = JsonParser.parseString(
        """{"results": [
          {"artistName": "Rez Band", "collectionName": "Between Heaven 'N Hell", "artworkUrl100": "https://i/bhnh/100x100bb.jpg"}
        ]}"""
    ).asJsonObject

    @Test
    fun `Deezer aceita o nome do titulo do video quando o album bate`() {
        assertEquals(
            "https://d/bhnh.jpg",
            LastfmService.capaDoDeezer(deezer, "Resurrection Band", album = "Between Heaven n Hell", outrosNomes = listOf("Rez Band")),
        )
    }

    @Test
    fun `iTunes aceita o nome do titulo do video quando o album bate`() {
        assertEquals(
            "https://i/bhnh/300x300bb.jpg",
            LastfmService.capaDoItunes(itunes, "Resurrection Band", album = "Between Heaven n Hell", outrosNomes = listOf("Rez Band")),
        )
    }

    @Test
    fun `sem o nome no titulo continua recusando`() {
        assertNull(LastfmService.capaDoDeezer(deezer, "Resurrection Band", album = "Between Heaven n Hell"))
    }

    @Test
    fun `nome do titulo com outro album nao vale`() {
        assertNull(
            LastfmService.capaDoDeezer(deezer, "Resurrection Band", album = "Colours", outrosNomes = listOf("Rez Band")),
        )
    }

    @Test
    fun `artista do titulo do video`() {
        assertEquals("Rez Band", LastfmService.artistaDoTitulo("Rez Band - The Main Event (HQ)"))
        assertNull(LastfmService.artistaDoTitulo("The Main Event"))
        assertNull(LastfmService.artistaDoTitulo(null))
    }
}
