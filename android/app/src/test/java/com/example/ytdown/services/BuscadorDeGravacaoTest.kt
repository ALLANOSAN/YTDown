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
     * Recusa + Discogs sem a faixa nao e "nao existe" nem "tudo fora do ar":
     * o disjuntor do reparo nao deve contar.
     */
    @Test
    fun `MusicBrainz recusou e Discogs nao achou nao conta como fontes fora`() = runTest {
        val planoB = Fonte(BuscaDeGravacao.NaoEncontrada)

        val busca = BuscadorDeGravacao(Fonte(BuscaDeGravacao.SemResposta), planoB).consultar("X", "Y")

        assertEquals(BuscaDeGravacao.RecusadaSemAchado, busca)
        assertEquals(1, planoB.chamadas)
    }

    @Test
    fun `sem plano B a recusa continua sem resposta`() = runTest {
        val semChave = object : FonteDeGravacao {
            override fun podeConsultar(title: String, artist: String) = false
            override suspend fun consultar(title: String, artist: String) = BuscaDeGravacao.NaoEncontrada
        }

        val busca = BuscadorDeGravacao(Fonte(BuscaDeGravacao.SemResposta), semChave).consultar("X", "Y")

        assertEquals(BuscaDeGravacao.SemResposta, busca)
    }

    @Test
    fun `apos tres recusas o MusicBrainz descansa e volta depois`() = runTest {
        var relogio = 0L
        val principal = Fonte(BuscaDeGravacao.SemResposta)
        val planoB = Fonte(BuscaDeGravacao.Encontrada(doDiscogs))
        val buscador = BuscadorDeGravacao(principal, planoB) { relogio }

        repeat(5) { buscador.consultar("X", "Y") }
        assertEquals(3, principal.chamadas)
        assertEquals(5, planoB.chamadas)

        relogio = 5 * 60 * 1000L
        buscador.consultar("X", "Y")
        assertEquals(4, principal.chamadas)
    }
}
