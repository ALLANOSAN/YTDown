package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Visto no aparelho (21/12/2026): 10 faixas da Resurrection Band ficaram como
 * "Rez Band - The Main Event (HQ)". "Rez Band" e outro nome da banda no
 * Discogs; buscado e gravado com esse prefixo, o titulo nunca ficava limpo.
 */
class ReparoComOutroNomeTest {

    private class BibliotecaFake(private val lista: List<DownloadItemEntity>) : BibliotecaDeAudio {
        override suspend fun itens(): List<DownloadItemEntity> = lista
        override suspend fun atualizar(item: DownloadItemEntity) = Unit
    }

    private class LookupQueAnota : RecordingLookup {
        val titulos = mutableListOf<String>()
        override suspend fun buscar(title: String, artist: String): MusicBrainzRecording? {
            titulos.add(title)
            return MusicBrainzRecording(title = title, artist = artist, album = "Between Heaven 'n Hell", releaseId = null, artistId = null)
        }
    }

    private class EnriquecedorFake : EnriquecedorDeItem {
        val titulos = mutableListOf<String>()
        override suspend fun enriquecer(audioPath: String, title: String?, artist: String?, album: String?, downloadId: String?) {
            titulos.add(title.orEmpty())
        }
        override suspend fun completarArtistaDoAlbum(audioPath: String, gravacao: MusicBrainzRecording?) = true
    }

    private class NomesFake(private val nomes: Map<String, List<String>>) : NomesDoArtista {
        override suspend fun outrosNomes(artista: String) = nomes[artista].orEmpty()
    }

    private val arquivo: File = File.createTempFile("faixa", ".m4a").apply { deleteOnExit() }

    private fun item() = DownloadItemEntity(
        id = "1", url = "https://youtu.be/x", title = "Rez Band - The Main Event (HQ)",
        outputPath = arquivo.absolutePath, status = "completed", progress = 1.0,
        artist = "Resurrection Band", album = "Between Heaven n Hell", albumArtPath = "/cache/capa.jpg",
    )

    @Test
    fun `busca e grava o titulo sem o outro nome da banda e sem o HQ`() = runTest {
        val lookup = LookupQueAnota()
        val enriquecedor = EnriquecedorFake()

        MetadataRepairer(
            BibliotecaFake(listOf(item())), lookup, enriquecedor,
            NomesFake(mapOf("Resurrection Band" to listOf("Rez Band"))),
        ).repairAll { _, _ -> }

        assertEquals("The Main Event", lookup.titulos.first())
        assertEquals(listOf("The Main Event"), enriquecedor.titulos)
    }
}
