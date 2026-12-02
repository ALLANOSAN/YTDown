package com.example.ytdown.services

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Respostas reais (reduzidas) de `database/search?artist=X&track=Y&type=master`.
 * O Discogs e o plano B para o que o MusicBrainz nao tem: "On the Rock" do
 * Leviticus nao existe la, e "Capitulo 4 Versiculo 3" caia numa coletanea.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SeletorDoDiscogsTest {

    private fun master(titulo: String, ano: String?, vararg formato: String) =
        """{ "title": "$titulo", "year": ${ano?.let { "\"$it\"" } ?: "null"},
             "format": [${formato.joinToString { "\"$it\"" }}] }"""

    private val stillLovingYou = JSONArray(
        "[" + listOf(
            master("Scorpions - Still Loving You", "1984", "Vinyl", "7\\\"", "Single", "45 RPM"),
            master("Scorpions - Gold Ballads", "1984", "Vinyl", "LP", "Compilation", "Stereo"),
            master("Scorpions - Love At First Sting", "1984", "Vinyl", "LP", "Album", "Stereo"),
            master("Scorpions - First Sting", "1985", "Laserdisc", "8\\\"", "EP", "NTSC"),
            master("Scorpions - World Wide Live", "1985", "Vinyl", "LP", "Album", "Stereo"),
        ).joinToString() + "]"
    )

    @Test
    fun `album de estudio vence single coletanea e video do mesmo ano`() {
        val escolha = SeletorDoDiscogs.escolher(stillLovingYou, "Scorpions")

        assertEquals("Love At First Sting", escolha?.album)
        assertEquals("1984", escolha?.ano)
        assertEquals("Scorpions", escolha?.artista)
    }

    @Test
    fun `coletanea mais antiga perde para o album de origem`() {
        val capitulo = JSONArray(
            "[" + listOf(
                master("Racionais MC's - Racionais MC's 25", "2014", "CD", "Compilation"),
                master("Racionais MC's - Ao Vivo", "2001", "CD", "Album"),
                master("Racionais MC's - Sobrevivendo No Inferno", "1997", "Vinyl", "LP", "Album"),
            ).joinToString() + "]"
        )

        assertEquals("Sobrevivendo No Inferno", SeletorDoDiscogs.escolher(capitulo, "Racionais Mc")?.album)
    }

    @Test
    fun `numero de desambiguacao sai do nome do artista`() {
        val leviticus = JSONArray(
            "[" + master("Leviticus (3) - The Strongest Power", "1985", "Vinyl", "LP", "Album", "Stereo") + "]"
        )

        val escolha = SeletorDoDiscogs.escolher(leviticus, "Leviticus")

        assertEquals("The Strongest Power", escolha?.album)
        assertEquals("Leviticus", escolha?.artista)
    }

    @Test
    fun `ao vivo pelo titulo nao e album de origem`() {
        val soAoVivo = JSONArray(
            "[" + listOf(
                master("Racionais MC's - Ao Vivo", "2001", "CD", "Album"),
                master("Scorpions - MTV Unplugged In Athens", "2013", "CD", "Album"),
            ).joinToString() + "]"
        )

        assertNull(SeletorDoDiscogs.escolher(soAoVivo, "Racionais MC's"))
    }

    @Test
    fun `disco de outro artista nao conta`() {
        val outro = JSONArray("[" + master("Queens Of The Stone Age - Songs For The Deaf", "2002", "CD", "Album") + "]")

        assertNull(SeletorDoDiscogs.escolher(outro, "Queen"))
    }
}
