package com.example.ytdown.services

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O picker aceita a gravacao se o artista buscado e QUALQUER um dos
 * creditados, mas a tag recebia sempre o primeiro credito: "Klaus Meine &
 * Scorpions" gravava a faixa em "Klaus Meine" e ela sumia do Scorpions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class MusicBrainzArtistaCreditadoTest {

    private val gravacao = JSONObject(
        """
        { "title": "Wind of Change", "artist-credit": [
          { "name": "Klaus Meine", "joinphrase": " & ", "artist": { "id": "a1", "name": "Klaus Meine" } },
          { "name": "Scorpions", "artist": { "id": "c3cceeed-3332-4cf0-8c4c-bbde425147b6", "name": "Scorpions" } }
        ]}
        """.trimIndent()
    )

    @Test
    fun `grava o artista buscado e nao o primeiro creditado`() {
        val credito = MusicBrainzService.creditoDoArtista(gravacao, "Scorpions")

        assertEquals("Scorpions", credito?.optString("name"))
        assertEquals("c3cceeed-3332-4cf0-8c4c-bbde425147b6", credito?.optString("id"))
    }

    @Test
    fun `The no YouTube ainda acha o credito`() {
        assertEquals("Scorpions", MusicBrainzService.creditoDoArtista(gravacao, "The Scorpions")?.optString("name"))
    }

    @Test
    fun `sem artista buscado fica o primeiro credito`() {
        assertEquals("Klaus Meine", MusicBrainzService.creditoDoArtista(gravacao, "")?.optString("name"))
    }
}
