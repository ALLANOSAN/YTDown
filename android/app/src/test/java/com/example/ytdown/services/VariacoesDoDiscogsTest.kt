package com.example.ytdown.services

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Outros nomes de um artista no Discogs ("Rez Band" e a Resurrection Band). */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class VariacoesDoDiscogsTest {

    private class FakeHttp(private val respostas: Map<String, HttpResponse>) : MusicBrainzHttpClient {
        val urls = mutableListOf<String>()
        override suspend fun get(url: String): HttpResponse {
            urls.add(url)
            return respostas.entries.firstOrNull { url.contains(it.key) }?.value ?: HttpResponse(404, "")
        }
    }

    private val busca = """{"results": [
        {"title": "Resurrection (2)", "id": 286997},
        {"title": "Resurrection Band", "id": 756459}]}"""
    private val artista = """{"name": "Resurrection Band",
        "namevariations": ["Band", "REZ", "REZ Band", "Rez", "Rez Band", "The Band"]}"""

    @Test
    fun `devolve as variacoes do artista de mesmo nome`() = runTest {
        val http = FakeHttp(mapOf("database/search" to HttpResponse(200, busca), "artists/756459" to HttpResponse(200, artista)))

        val nomes = DiscogsService(http, chaveConfigurada = true).outrosNomes("Resurrection Band")

        assertTrue("Rez Band" in nomes)
        assertTrue(http.urls[0].contains("type=artist"))
    }

    @Test
    fun `segunda consulta do mesmo artista nao vai a rede`() = runTest {
        val http = FakeHttp(mapOf("database/search" to HttpResponse(200, busca), "artists/756459" to HttpResponse(200, artista)))
        val discogs = DiscogsService(http, chaveConfigurada = true)

        discogs.outrosNomes("Resurrection Band")
        discogs.outrosNomes("Resurrection Band")

        assertEquals(2, http.urls.size)
    }

    @Test
    fun `sem artista de mesmo nome nao ha variacoes`() = runTest {
        val http = FakeHttp(mapOf("database/search" to HttpResponse(200, """{"results": [{"title": "Resurrection (2)", "id": 1}]}""")))

        assertEquals(emptyList<String>(), DiscogsService(http, chaveConfigurada = true).outrosNomes("Resurrection Band"))
    }

    @Test
    fun `sem chave nao chama a rede`() = runTest {
        val http = FakeHttp(emptyMap())

        assertEquals(emptyList<String>(), DiscogsService(http, chaveConfigurada = false).outrosNomes("Resurrection Band"))
        assertEquals(0, http.urls.size)
    }
}
