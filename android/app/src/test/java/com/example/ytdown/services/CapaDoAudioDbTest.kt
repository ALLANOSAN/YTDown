package com.example.ytdown.services

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * TheAudioDB como mais uma fonte de capa (chave gratuita "123", 30 pedidos
 * por minuto). Testado na API real em 21/12/2026: com o nome exato do album
 * achou 5 de 6 discos da biblioteca, inclusive "Between Heaven 'n Hell".
 */
class CapaDoAudioDbTest {

    private fun resposta(artista: String, album: String, capa: String?) = JsonParser.parseString(
        """{"album": [{"strArtist": "$artista", "strAlbum": "$album", "strAlbumThumb": ${capa?.let { "\"$it\"" } ?: "null"}}]}"""
    ).asJsonObject

    @Test
    fun `devolve a capa do album do artista`() {
        assertEquals(
            "https://r2.theaudiodb.com/bhnh.jpg",
            LastfmService.capaDoAudioDb(
                resposta("Resurrection Band", "Between Heaven 'n Hell", "https://r2.theaudiodb.com/bhnh.jpg"),
                "Resurrection Band", "Between Heaven 'n Hell",
            ),
        )
    }

    @Test
    fun `album de outro artista nao vale`() {
        assertNull(LastfmService.capaDoAudioDb(resposta("Adriano Carvalho", "Desesperado", "https://x.jpg"), "David Carvalho", "Desesperado"))
    }

    @Test
    fun `outro album do artista nao vale`() {
        assertNull(LastfmService.capaDoAudioDb(resposta("Petra", "Beat the System", "https://x.jpg"), "Petra", "This Means War"))
    }

    @Test
    fun `album sem capa nao devolve nada`() {
        assertNull(LastfmService.capaDoAudioDb(resposta("Petra", "Beat the System", null), "Petra", "Beat the System"))
    }

    @Test
    fun `sem resultado nao devolve nada`() {
        assertNull(LastfmService.capaDoAudioDb(JsonParser.parseString("""{"album": null}""").asJsonObject, "Petra", "X"))
    }
}
