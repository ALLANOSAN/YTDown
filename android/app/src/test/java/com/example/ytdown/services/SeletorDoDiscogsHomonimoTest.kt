package com.example.ytdown.services

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Visto no aparelho (21/12/2026): "Now!" (Scorpions, Blackout) foi gravada no
 * album "Hello Josephine!" de 1965 — de "The Scorpions", OUTRA banda. O
 * Discogs devolveu as duas; ignorando o "The", a de 1965 era a mais antiga.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SeletorDoDiscogsHomonimoTest {

    private fun master(titulo: String, ano: String) =
        """{"title": "$titulo", "year": "$ano", "format": ["Vinyl", "LP", "Album"]}"""

    @Test
    fun `com o nome exato a banda de nome com The e outra`() {
        val masters = JSONArray(
            "[" + listOf(
                master("The Scorpions - Hello Josephine!", "1965"),
                master("Scorpions - Blackout", "1982"),
            ).joinToString(",") + "]"
        )

        assertEquals("Blackout", SeletorDoDiscogs.escolher(masters, "Scorpions")?.album)
    }

    @Test
    fun `sem o nome exato o The continua valendo`() {
        // O YouTube escreve "Beatles" e o Discogs "The Beatles".
        val masters = JSONArray("[" + master("The Beatles - Abbey Road", "1969") + "]")

        assertEquals("Abbey Road", SeletorDoDiscogs.escolher(masters, "Beatles")?.album)
    }
}
