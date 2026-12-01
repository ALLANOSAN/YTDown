package com.example.ytdown.services

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A correcao de uma faixa mostra as opcoes do MusicBrainz para o usuario
 * escolher o album, em vez de confiar so no picker.
 *
 * Fixture: resposta real de `recording:"Send Me an Angel" AND
 * artist:"Scorpions"` (2026-12-01), reduzida aos campos lidos e a um
 * punhado de gravacoes. A gravacao do Real Life e artificial (IDs
 * inventados): a busca Lucene casa outros artistas com o mesmo titulo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class CandidatosDeAlbumTest {

    private val scorpions = """
        {"id": "c3cceeed-3332-4cf0-8c4c-bbde425147b6", "name": "Scorpions"}
    """.trimIndent()

    private val sendMeAnAngel = JSONArray(
        """
        [
          { "id": "4530f740-0000-0000-0000-000000000000", "title": "Send Me an Angel",
            "artist-credit": [{ "name": "Scorpions", "artist": $scorpions }],
            "releases": [
              { "id": "4530f740-3ca7-402e-8e56-f6b1d09e1586", "title": "02.10.2009 - Essen Grugahalle",
                "date": "2009-10-02", "release-group": { "id": "ca87ca88-cc31-4888-802b-dd9c3fbac612",
                "primary-type": "Album", "secondary-types": ["Live"] } }
            ] },
          { "id": "8d722d92-d946-42a7-9e09-93729bcd67d7", "title": "Send Me an Angel",
            "artist-credit": [{ "name": "Scorpions", "artist": $scorpions }],
            "releases": [
              { "id": "dd1a1c1a-d97c-4088-987f-a6e01805b7f9", "title": "The Best Of",
                "date": "2008", "release-group": { "id": "0ebbe7bc-8282-4bad-b83b-56e5c4354e40",
                "primary-type": "Album", "secondary-types": ["Compilation"] } }
            ] },
          { "id": "1617d177-2ac2-4344-8223-9be74d24a3eb", "title": "Send Me an Angel",
            "artist-credit": [{ "name": "Scorpions", "artist": $scorpions }],
            "releases": [
              { "id": "f8fba5b4-6c0e-40bb-a746-b41c5625ae36", "title": "Music for Rocking",
                "date": "2007", "artist-credit": [{ "artist": { "id": "89ad4ac3-39f7-470e-963a-56509c546377",
                "name": "Various Artists" } }],
                "release-group": { "id": "cc93f6ea-156a-4c5d-b81b-e2efe316c66d", "primary-type": "Album" } }
            ] },
          { "id": "93863df1-eb0f-489c-aa35-67fba6d33009", "title": "Send Me an Angel",
            "artist-credit": [{ "name": "Scorpions", "artist": $scorpions }],
            "releases": [
              { "id": "dc2c553a-9fec-4f08-89e1-3254507c233c", "title": "Crazy World",
                "date": "2013-10-23", "release-group": { "id": "d8a27312-3b03-36a0-a184-49b032528c1d",
                "primary-type": "Album" } },
              { "id": "c43fb2cc-4c43-4d89-b236-0cff3aa2cde3", "title": "Send Me an Angel / Everybody Plays the Fool",
                "date": "1991", "release-group": { "id": "2d285817-99c6-4a6c-a849-16414408a293",
                "primary-type": "Single" } },
              { "id": "929e4aca-16bb-48a4-bf5d-60277c658535", "title": "Crazy World",
                "date": "1990", "release-group": { "id": "d8a27312-3b03-36a0-a184-49b032528c1d",
                "primary-type": "Album" } }
            ] },
          { "id": "a03ca756-bfcd-4582-b43b-8c65d5b5c97d", "title": "Send Me an Angel",
            "artist-credit": [{ "name": "Scorpions", "artist": $scorpions }],
            "releases": [
              { "id": "acf1ab18-80eb-4b13-97a1-c46f2f00f8c2", "title": "Send Me an Angel / Wind of Change",
                "date": "1991", "release-group": { "id": "edb4cfb7-8609-4f65-b8fa-496ad4a23c95",
                "primary-type": "Single" } }
            ] },
          { "id": "00000000-0000-0000-0000-00000000aaaa", "title": "Send Me an Angel",
            "artist-credit": [{ "name": "Real Life", "artist": { "id": "00000000-0000-0000-0000-00000000bbbb", "name": "Real Life" } }],
            "releases": [
              { "id": "00000000-0000-0000-0000-00000000cccc", "title": "Heartland",
                "date": "1983", "release-group": { "id": "00000000-0000-0000-0000-00000000dddd",
                "primary-type": "Album" } }
            ] }
        ]
        """.trimIndent()
    )

    private val candidatos = MusicBrainzService.candidatosDeAlbum(sendMeAnAngel, "Scorpions", "Send Me an Angel")

    @Test
    fun `o album sugerido pelo picker vem primeiro e marcado`() {
        val primeiro = candidatos.first()
        assertEquals("Crazy World", primeiro.album)
        assertEquals("1990", primeiro.ano)
        assertEquals(TipoDeLancamento.ALBUM, primeiro.tipo)
        assertTrue(primeiro.sugerido)
        assertEquals(1, candidatos.count { it.sugerido })
    }

    @Test
    fun `o resto vem em ordem cronologica`() {
        assertEquals(
            listOf(
                "Crazy World",
                "Send Me an Angel / Everybody Plays the Fool",
                "Send Me an Angel / Wind of Change",
                "Music for Rocking",
                "The Best Of",
                "02.10.2009 - Essen Grugahalle",
            ),
            candidatos.map { it.album },
        )
    }

    @Test
    fun `cada lancamento diz o seu tipo`() {
        val tipos = candidatos.associate { it.album to it.tipo }
        assertEquals(TipoDeLancamento.SINGLE, tipos["Send Me an Angel / Wind of Change"])
        assertEquals(TipoDeLancamento.COLETANEA, tipos["The Best Of"])
        // Varios artistas sem secondary-type continua sendo coletanea
        assertEquals(TipoDeLancamento.COLETANEA, tipos["Music for Rocking"])
        assertEquals(TipoDeLancamento.AO_VIVO, tipos["02.10.2009 - Essen Grugahalle"])
    }

    @Test
    fun `reedicao do mesmo disco aparece uma vez so com a data mais antiga`() {
        val crazyWorld = candidatos.filter { it.album == "Crazy World" }
        assertEquals(1, crazyWorld.size)
        assertEquals("929e4aca-16bb-48a4-bf5d-60277c658535", crazyWorld.single().releaseId)
        assertEquals("93863df1-eb0f-489c-aa35-67fba6d33009", crazyWorld.single().recordingId)
    }

    @Test
    fun `gravacao de outro artista com o mesmo titulo fica de fora`() {
        assertTrue(candidatos.none { it.album == "Heartland" })
        assertTrue(candidatos.all { it.artista == "Scorpions" })
    }

    @Test
    fun `sem gravacao do artista nao ha candidato`() {
        assertEquals(
            emptyList<CandidatoDeAlbum>(),
            MusicBrainzService.candidatosDeAlbum(sendMeAnAngel, "Stryper", "Send Me an Angel"),
        )
    }
}
