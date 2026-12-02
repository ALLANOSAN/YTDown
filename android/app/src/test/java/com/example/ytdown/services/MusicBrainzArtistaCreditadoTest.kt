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

    /**
     * Gravado como "Racionais Mc"; o MusicBrainz credita "Racionais MC\u2019s".
     * O picker exigia o nome exato e rejeitava o resultado certo: as 19
     * faixas da playlist ficavam como nao encontradas (visto no aparelho).
     */
    @Test
    fun `variacao Mc Mcs MC's ainda e o mesmo artista`() {
        val racionais = org.json.JSONArray(
            """[{ "title": "Crime vai e vem", "artist-credit": [
              { "name": "Racionais MC\u2019s", "artist": { "id": "r1", "name": "Racionais MC\u2019s" } } ],
              "releases": [{ "title": "Nada como Um Dia Ap\u00f3s o Outro Dia", "date": "2002",
                "release-group": { "primary-type": "Album" } }] }]"""
        )
        for (gravado in listOf("Racionais Mc", "Racionais Mcs", "Racionais MC's")) {
            val escolha = MusicBrainzService.pickOriginalRecording(racionais, gravado, "Crime vai e vem")
            assertEquals(gravado, "Nada como Um Dia Ap\u00f3s o Outro Dia", escolha?.release?.optString("title"))
        }
    }

    @Test
    fun `banda de nome parecido continua sendo outra`() {
        val queens = org.json.JSONArray(
            """[{ "title": "No One Knows", "artist-credit": [
              { "name": "Queens of the Stone Age", "artist": { "id": "q1", "name": "Queens of the Stone Age" } } ],
              "releases": [{ "title": "Songs for the Deaf", "date": "2002", "release-group": { "primary-type": "Album" } }] }]"""
        )
        assertEquals(null, MusicBrainzService.pickOriginalRecording(queens, "Queen", "No One Knows"))
    }
}
