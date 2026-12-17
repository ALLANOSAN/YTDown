package com.example.ytdown.services

import com.example.ytdown.utils.MetadataUtils
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Versoes de mesmo titulo: estudio, ao vivo e regravacao. Duracoes reais do
 * MusicBrainz (14/12/2026) para "Blackout" e "Wind of Change" (Scorpions):
 * 1982 = 229,0 s, MTV Unplugged in Athens = 297,64 s, ao vivo de 1993 = 341 s.
 * 19 faixas do Unplugged tinham ido para discos de estudio.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class MusicBrainzVersaoTest {

    private fun rec(id: String, titulo: String, lengthMs: Long, vararg releases: String) =
        """{"id":"$id","title":"$titulo","length":$lengthMs,
           "artist-credit":[{"name":"Scorpions","artist":{"id":"a","name":"Scorpions"}}],
           "releases":[${releases.joinToString(",")}]}"""

    private fun rel(id: String, album: String, data: String, vararg secundarios: String) =
        """{"id":"$id","title":"$album","date":"$data","release-group":{"id":"rg-$id","title":"$album",
           "primary-type":"Album","secondary-types":[${secundarios.joinToString(",") { "\"$it\"" }}]}}"""

    private val blackout = JSONArray(
        "[" + listOf(
            rec("estudio", "Blackout", 229_000, rel("r1982", "Blackout", "1982")),
            rec("unplugged", "Blackout", 297_640, rel("rAthens", "MTV Unplugged in Athens", "2013-11-29", "Live")),
        ).joinToString(",") + "]"
    )

    private val windOfChange = JSONArray(
        "[" + listOf(
            rec("estudio", "Wind of Change", 312_000, rel("rCrazy", "Crazy World", "1990")),
            rec("tour", "Wind of Change", 341_000, rel("rTour", "Crazy World: Recording Live During Wind of Change Tour", "1993", "Live")),
            rec("athens", "Wind of Change", 331_000, rel("rAthens", "MTV Unplugged in Athens", "2013-11-29", "Live")),
        ).joinToString(",") + "]"
    )

    @Test
    fun `duracao do Unplugged escolhe o Unplugged mesmo sem a marca`() {
        val escolha = MusicBrainzService.pickOriginalRecording(blackout, "Scorpions", "Blackout", duracaoMs = 297_600)
        assertEquals("MTV Unplugged in Athens", MusicBrainzService.tituloDoAlbum(escolha!!.release))
    }

    @Test
    fun `duracao do estudio continua no disco de 1982`() {
        val escolha = MusicBrainzService.pickOriginalRecording(blackout, "Scorpions", "Blackout", duracaoMs = 228_300)
        assertEquals("Blackout", MusicBrainzService.tituloDoAlbum(escolha!!.release))
    }

    @Test
    fun `sem duracao mantem a regra antiga do estudio`() {
        val escolha = MusicBrainzService.pickOriginalRecording(blackout, "Scorpions", "Blackout")
        assertEquals("Blackout", MusicBrainzService.tituloDoAlbum(escolha!!.release))
    }

    @Test
    fun `marca MTV Unplugged prefere o disco com esse nome ao ao vivo mais antigo`() {
        // Video cortado: 223 s nao bate com nenhuma gravacao, e a marca decide.
        val escolha = MusicBrainzService.pickOriginalRecording(
            windOfChange, "Scorpions", "Wind of Change", duracaoMs = 223_000, marcaAoVivo = "MTV Unplugged",
        )
        assertEquals("MTV Unplugged in Athens", MusicBrainzService.tituloDoAlbum(escolha!!.release))
    }

    @Test
    fun `marca no titulo e reconhecida e tirada da busca`() {
        assertEquals("MTV Unplugged", MetadataUtils.marcaDeAoVivo("Blackout (MTV Unplugged)(M4A_128K)"))
        assertEquals("Blackout", MetadataUtils.semMarcaDeAoVivo("Blackout (MTV Unplugged)"))
        assertEquals("Ao Vivo", MetadataUtils.marcaDeAoVivo("Mais Alto - Ao Vivo"))
    }

    @Test
    fun `live como palavra do titulo nao e marca`() {
        assertNull(MetadataUtils.marcaDeAoVivo("Live and Let Die"))
        assertEquals("Live and Let Die", MetadataUtils.semMarcaDeAoVivo("Live and Let Die"))
    }

    @Test
    fun `The no comeco sai na segunda tentativa`() {
        assertEquals("Death Of The Dying", MusicBrainzService.semArtigoInicial("The Death Of The Dying (HQ)"))
        assertNull(MusicBrainzService.semArtigoInicial("O Segredo"))
    }
}
