package com.example.ytdown.services

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Resposta real (reduzida) para `recording:"Judas' Kiss" AND artist:"Petra"`.
 * So a gravacao da coletanea "40th Anniversary" usa apostrofo ASCII; a do
 * album de origem usa U+2019. Com a busca em ASCII e o titulo comparado
 * exato, so a coletanea sobrava e virava o album (visto no aparelho).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class MusicBrainzApostrofoTest {

    private val judasKiss = JSONArray(
        """
        [
          { "title": "Judas' Kiss",
            "artist-credit": [{ "name": "Petra", "artist": { "id": "p", "name": "Petra" } }],
            "releases": [{ "title": "40th Anniversary (Deluxe Edition)", "date": "2013-07-30",
              "release-group": { "primary-type": "Album", "secondary-types": ["Compilation"] } }] },
          { "title": "Judas’ Kiss",
            "artist-credit": [{ "name": "Petra", "artist": { "id": "p", "name": "Petra" } }],
            "releases": [
              { "title": "Petra Means Rock", "date": "1989",
                "release-group": { "primary-type": "Album", "secondary-types": ["Compilation"] } },
              { "title": "More Power to Ya", "date": "1982-09-21",
                "release-group": { "primary-type": "Album" } }
            ] }
        ]
        """.trimIndent()
    )

    @Test
    fun `apostrofo curvo e reto sao o mesmo titulo`() {
        val escolha = MusicBrainzService.pickOriginalRecording(judasKiss, "Petra", "Judas' Kiss")

        assertEquals("More Power to Ya", escolha?.release?.optString("title"))
    }

    @Test
    fun `lista de opcoes tambem traz o album com apostrofo curvo`() {
        val albuns = MusicBrainzService.candidatosDeAlbum(judasKiss, "Petra", "Judas' Kiss").map { it.album }

        assert("More Power to Ya" in albuns) { "faltou o album de origem: $albuns" }
    }

    /**
     * Resposta real: o estudio e "Expresso da meia-noite"; so o ao vivo e
     * "meia noite". O titulo do YouTube vinha sem hifen e o ao vivo virava
     * o album (visto no aparelho).
     */
    @Test
    fun `hifen e espaco no titulo sao a mesma coisa`() {
        val expresso = JSONArray(
            """
            [
              { "title": "Expresso da meia noite",
                "artist-credit": [{ "name": "Racionais MC\u2019s", "artist": { "id": "r", "name": "Racionais MC\u2019s" } }],
                "releases": [{ "title": "1000 trutas, 1000 tretas", "date": "2006",
                  "release-group": { "primary-type": "Album", "secondary-types": ["Live"] } }] },
              { "title": "Expresso da meia-noite",
                "artist-credit": [{ "name": "Racionais MC\u2019s", "artist": { "id": "r", "name": "Racionais MC\u2019s" } }],
                "releases": [{ "title": "Nada como Um Dia Ap\u00f3s o Outro Dia", "date": "2002-05-24",
                  "release-group": { "primary-type": "Album" } }] }
            ]
            """.trimIndent()
        )

        val escolha = MusicBrainzService.pickOriginalRecording(expresso, "Racionais Mc", "Expresso da meia noite")

        assertEquals("Nada como Um Dia Ap\u00f3s o Outro Dia", escolha?.release?.optString("title"))
    }

    /**
     * Visto no aparelho: o mesmo disco aparecia como "Humanity: Hour I" e
     * "Humanity Hour I" — edicoes com grafias diferentes partiam o album em
     * dois na biblioteca. O nome do release-group e o do disco.
     */
    @Test
    fun `album usa o nome do disco e nao o da edicao`() {
        val edicao = org.json.JSONObject(
            """{ "title": "Humanity Hour I", "release-group": { "title": "Humanity: Hour I", "primary-type": "Album" } }"""
        )
        assertEquals("Humanity: Hour I", MusicBrainzService.tituloDoAlbum(edicao))
        assertEquals("Blackout", MusicBrainzService.tituloDoAlbum(org.json.JSONObject("""{ "title": "Blackout" }""")))
    }
}
