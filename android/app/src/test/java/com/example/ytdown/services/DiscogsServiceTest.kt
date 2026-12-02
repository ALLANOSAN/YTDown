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
        assertTrue(http.urls.single().contains("track=On+The+Rocks"))
        assertTrue(http.urls.single().contains("type=master"))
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

    @Test
    fun `sem chave no build nao chama a rede`() = runTest {
        val http = FakeHttp(HttpResponse(200, corpoLeviticus))

        val busca = DiscogsService(http, chaveConfigurada = false).consultar("On The Rocks", "Leviticus")

        assertEquals(BuscaDeGravacao.NaoEncontrada, busca)
        assertEquals(0, http.urls.size)
    }
}
