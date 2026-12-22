package com.example.ytdown.services

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Visto no aparelho (21/12/2026): "Is There Anybody There" (Scorpions) foi
 * para o single e nao para o Lovedrive. O arquivo tem 238 s; a gravacao do
 * Lovedrive no MusicBrainz, 247 s — fora da tolerancia de 7 s. Dentro do
 * tempo so sobravam coletaneas, e a faixa caiu nelas. Dados reais da busca.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class MusicBrainzAlbumOriginalTest {

    private fun rec(id: String, lengthMs: Long, vararg releases: String) =
        """{"id":"$id","title":"Is There Anybody There","length":$lengthMs,
           "artist-credit":[{"name":"Scorpions","artist":{"id":"a","name":"Scorpions"}}],
           "releases":[${releases.joinToString(",")}]}"""

    private fun rel(id: String, album: String, data: String, primario: String, vararg secundarios: String) =
        """{"id":"$id","title":"$album","date":"$data","release-group":{"id":"rg-$id","title":"$album",
           "primary-type":"$primario","secondary-types":[${secundarios.joinToString(",") { "\"$it\"" }}]}}"""

    private val busca = JSONArray(
        "[" + listOf(
            rec("acoustica", 269_000, rel("r1", "Acoustica", "2001-05-14", "Album", "Live")),
            rec("best70", 235_000, rel("r2", "Best of the 70's: 60 Fantastic Songs", "1999", "Album", "Compilation")),
            rec("greatest", 258_000, rel("r3", "The Greatest Hits", "2003", "Album", "Compilation")),
            rec("back70", 238_733, rel("r4", "Back to the 70's, Volume 2", "1992", "Album", "Compilation")),
            rec("platinum", 236_800, rel("r5", "The Platinum Collection", "2019", "Album", "Compilation")),
            rec("single", 237_500, rel("r6", "Is There Anybody There / Can't Get Enough", "1979", "Single")),
            rec("lovedrive", 247_000, rel("r7", "Lovedrive", "1979-02-25", "Album")),
            rec("livebites", 248_000, rel("r8", "Live Bites", "2010-06-23", "Album", "Live")),
        ).joinToString(",") + "]"
    )

    @Test
    fun `so coletanea e single no tempo vai para o album original`() {
        val escolha = MusicBrainzService.pickOriginalRecording(busca, "Scorpions", "Is There Anybody There", duracaoMs = 237_992)
        assertEquals("Lovedrive", MusicBrainzService.tituloDoAlbum(escolha!!.release))
    }

    @Test
    fun `sem duracao tambem e o album original`() {
        val escolha = MusicBrainzService.pickOriginalRecording(busca, "Scorpions", "Is There Anybody There")
        assertEquals("Lovedrive", MusicBrainzService.tituloDoAlbum(escolha!!.release))
    }

    /** "Now!" (Scorpions): o arquivo tem 154,8 s; o single de 1982 e o Blackout estao no tempo. */
    @Test
    fun `Now vai para o Blackout e nao para o single`() {
        fun recNow(id: String, lengthMs: Long, vararg releases: String) = rec(id, lengthMs, *releases).replace("Is There Anybody There", "Now!")
        val now = JSONArray(
            "[" + listOf(
                recNow("single", 153_000, rel("s1", "No One Like You", "1982", "Single")),
                recNow("platinum", 152_398, rel("p1", "The Platinum Collection", "2019", "Album", "Compilation")),
                recNow("blackout", 155_600, rel("b1", "The Platinum Collection", "2006", "Album", "Compilation"), rel("b2", "Blackout", "1982", "Album")),
                recNow("single2", 156_000, rel("s2", "When the Smoke Is Going Down / Now!", "1982", "Single")),
            ).joinToString(",") + "]"
        )
        val escolha = MusicBrainzService.pickOriginalRecording(now, "Scorpions", "Now!", duracaoMs = 154_841)
        assertEquals("Blackout", MusicBrainzService.tituloDoAlbum(escolha!!.release))
    }
}
