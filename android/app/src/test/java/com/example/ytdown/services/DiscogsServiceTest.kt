package com.example.ytdown.services

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class DiscogsServiceTest {

    private class FakeHttp(private val resposta: HttpResponse) : MusicBrainzHttpClient {
        val urls = mutableListOf<String>()
        override suspend fun get(url: String): HttpResponse {
            urls.add(url)
            return resposta
        }
    }

    private val corpoLeviticus = """
        {"results": [{"title": "Leviticus (3) - The Strongest Power", "year": "1985",
          "format": ["Vinyl", "LP", "Album", "Stereo"]}]}
    """.trimIndent()

    @Test
    fun `acha o album e devolve como gravacao`() = runTest {
        val http = FakeHttp(HttpResponse(200, corpoLeviticus))

        val busca = DiscogsService(http, chaveConfigurada = true).consultar("On The Rocks", "Leviticus")

        val gravacao = (busca as BuscaDeGravacao.Encontrada).gravacao
        assertEquals("The Strongest Power", gravacao.album)
        assertEquals("1985", gravacao.year)
        assertEquals("On The Rocks", gravacao.title)
        assertEquals("Leviticus", gravacao.artist)
        assertEquals(2, http.urls.size)
        assertTrue(http.urls[0].contains("track=On+The+Rocks"))
        assertTrue(http.urls[0].contains("type=master"))
    }

    @Test
    fun `limite de requisicoes e sem resposta e nao nao encontrada`() = runTest {
        val busca = DiscogsService(FakeHttp(HttpResponse(429, "")), chaveConfigurada = true)
            .consultar("On The Rocks", "Leviticus")

        assertEquals(BuscaDeGravacao.SemResposta, busca)
    }

    @Test
    fun `nenhum album de origem e nao encontrada`() = runTest {
        val busca = DiscogsService(FakeHttp(HttpResponse(200, """{"results": []}""")), chaveConfigurada = true)
            .consultar("Faixa", "Leviticus")

        assertEquals(BuscaDeGravacao.NaoEncontrada, busca)
    }

    /** "O Segredo" (Fruto Sagrado) nao tem master no Discogs, so releases. */
    @Test
    fun `sem master busca nos releases`() = runTest {
        val http = object : MusicBrainzHttpClient {
            val urls = mutableListOf<String>()
            override suspend fun get(url: String): HttpResponse {
                urls.add(url)
                return if ("type=master" in url) {
                    HttpResponse(200, """{"results": []}""")
                } else {
                    HttpResponse(200, """{"results": [{"title": "Fruto Sagrado - O Segredo", "year": "2001", "format": ["CD", "Album"]}]}""")
                }
            }
        }

        val busca = DiscogsService(http, chaveConfigurada = true).consultar("Livre Arbítrio", "Fruto Sagrado")

        assertEquals("O Segredo", (busca as BuscaDeGravacao.Encontrada).gravacao.album)
        assertEquals(2, http.urls.size)
        assertTrue(http.urls[1].contains("type=release"))
    }

    @Test
    fun `sem chave no build nao chama a rede`() = runTest {
        val http = FakeHttp(HttpResponse(200, corpoLeviticus))

        val busca = DiscogsService(http, chaveConfigurada = false).consultar("On The Rocks", "Leviticus")

        assertEquals(BuscaDeGravacao.NaoEncontrada, busca)
        assertEquals(0, http.urls.size)
    }

    /** Resposta real reduzida: "Indiferenca" so existe como release, sem master. */
    private val oficina = object : MusicBrainzHttpClient {
        override suspend fun get(url: String): HttpResponse {
            val discos = if ("type=master" in url) {
                listOf("Acústico" to "1999", "Acústico Ao Vivo - Olympia" to "2000")
            } else {
                listOf("Indiferença" to "1996")
            }
            val json = discos.joinToString { (nome, ano) ->
                """{"title": "Oficina G3 - $nome", "year": "$ano", "format": ["CD", "Album"]}"""
            }
            return HttpResponse(200, """{"results": [$json]}""")
        }
    }

    @Test
    fun `release sem master entra mesmo havendo master`() = runTest {
        val busca = DiscogsService(oficina, chaveConfigurada = true).consultar("Davi", "Oficina G3")

        assertEquals("Indiferença", (busca as BuscaDeGravacao.Encontrada).gravacao.album)
    }

    @Test
    fun `titulo ao vivo prefere o disco ao vivo`() = runTest {
        val busca = DiscogsService(oficina, chaveConfigurada = true).consultar("Davi (Ao Vivo)", "Oficina G3")

        assertEquals("Acústico Ao Vivo - Olympia", (busca as BuscaDeGravacao.Encontrada).gravacao.album)
    }

    @Test
    fun `opcoes manuais incluem o ao vivo depois dos de estudio`() = runTest {
        val opcoes = DiscogsService(oficina, chaveConfigurada = true).opcoes("Davi", "Oficina G3").orEmpty()

        assertEquals(listOf("Indiferença", "Acústico", "Acústico Ao Vivo - Olympia"), opcoes.map { it.album })
        assertEquals(TipoDeLancamento.AO_VIVO, opcoes.last().tipo)
    }
}
