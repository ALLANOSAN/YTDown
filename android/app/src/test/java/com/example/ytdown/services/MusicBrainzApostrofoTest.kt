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
}
