package com.example.ytdown.services

import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Discogs e plano B: so entra quando o MusicBrainz responde que nao tem a faixa. */
class BuscadorDeGravacaoTest {

    private val doMusicBrainz = MusicBrainzRecording(
        title = "Still Loving You", artist = "Scorpions", album = "Love at First Sting",
        releaseId = "r", releaseGroupId = "g", artistId = "a",
    )
    private val doDiscogs = MusicBrainzRecording(
        title = "On The Rocks", artist = "Leviticus", album = "The Strongest Power",
        releaseId = null, releaseGroupId = null, artistId = null,
    )

    private class Fonte(private val resposta: BuscaDeGravacao) : FonteDeGravacao {
        var chamadas = 0
        override suspend fun consultar(title: String, artist: String): BuscaDeGravacao {
            chamadas++
            return resposta
        }
    }

    @Test
    fun `MusicBrainz achou entao o Discogs nem e consultado`() = runTest {
        val planoB = Fonte(BuscaDeGravacao.Encontrada(doDiscogs))

        val busca = BuscadorDeGravacao(Fonte(BuscaDeGravacao.Encontrada(doMusicBrainz)), planoB)
            .consultar("Still Loving You", "Scorpions")

        assertEquals(BuscaDeGravacao.Encontrada(doMusicBrainz), busca)
        assertEquals(0, planoB.chamadas)
    }

    @Test
    fun `MusicBrainz sem a faixa cai no Discogs`() = runTest {
        val busca = BuscadorDeGravacao(Fonte(BuscaDeGravacao.NaoEncontrada), Fonte(BuscaDeGravacao.Encontrada(doDiscogs)))
            .consultar("On The Rocks", "Leviticus")

        assertEquals(BuscaDeGravacao.Encontrada(doDiscogs), busca)
    }

    /** MusicBrainz recusou (503): tenta o Discogs e marca que veio por recusa. */
    @Test
    fun `MusicBrainz recusou cai no Discogs marcado`() = runTest {
        val planoB = Fonte(BuscaDeGravacao.Encontrada(doDiscogs))

        val busca = BuscadorDeGravacao(Fonte(BuscaDeGravacao.SemResposta), planoB).consultar("X", "Y")

        assertEquals(BuscaDeGravacao.Encontrada(doDiscogs, recusadoPeloMusicBrainz = true), busca)
        assertEquals(1, planoB.chamadas)
    }

    /**
     * Recusa + Discogs sem a faixa continua sem resposta: o MusicBrainz nao
     * disse que a faixa nao existe, e o disjuntor do reparo precisa saber.
     */
    @Test
    fun `MusicBrainz recusou e Discogs nao achou continua sem resposta`() = runTest {
        val planoB = Fonte(BuscaDeGravacao.NaoEncontrada)

        val busca = BuscadorDeGravacao(Fonte(BuscaDeGravacao.SemResposta), planoB).consultar("X", "Y")

        assertEquals(BuscaDeGravacao.SemResposta, busca)
        assertEquals(1, planoB.chamadas)
    }
}
