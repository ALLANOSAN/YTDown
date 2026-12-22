package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.BuscaDeGravacao
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Visto no aparelho (21/12/2026): sem internet na rua, o reparo pausou com
 * 198 faixas pendentes. As ja conferidas viviam so na memoria: com o app
 * fechado pelo Android, o reparo seguinte recomecava da faixa 1.
 */
class RetomadaDoReparoTest {

    private class BibliotecaFake(private val lista: List<DownloadItemEntity>) : BibliotecaDeAudio {
        override suspend fun itens(): List<DownloadItemEntity> = lista
        override suspend fun atualizar(item: DownloadItemEntity) = Unit
    }

    /** Responde as [comRede] primeiras consultas; depois, sem resposta. */
    private class LookupQueCai(private val comRede: Int) : RecordingLookup {
        val titulos = mutableListOf<String>()
        override suspend fun buscar(title: String, artist: String): MusicBrainzRecording? = null
        override suspend fun consultar(title: String, artist: String): BuscaDeGravacao {
            titulos.add(title)
            return if (titulos.size <= comRede) BuscaDeGravacao.NaoEncontrada else BuscaDeGravacao.SemResposta
        }
    }

    private class EnriquecedorFake : EnriquecedorDeItem {
        override suspend fun enriquecer(audioPath: String, title: String?, artist: String?, album: String?, downloadId: String?) = Unit
        override suspend fun completarArtistaDoAlbum(audioPath: String, gravacao: MusicBrainzRecording?) = true
    }

    private val arquivo: File = File.createTempFile("faixa", ".m4a").apply { deleteOnExit() }

    private fun itens(n: Int) = (1..n).map {
        DownloadItemEntity(
            id = "$it", url = "u", title = "Faixa $it", outputPath = arquivo.absolutePath,
            status = "completed", progress = 1.0, artist = "Petra", album = "Beat the System",
            albumArtPath = "/capa.jpg",
        )
    }

    @Test
    fun `reparo novo depois do app fechado continua de onde parou`() = runTest {
        val memoria = MemoriaDoReparoEmMemoria()
        val biblioteca = BibliotecaFake(itens(10))

        // 4 respondidas, depois a rede cai: 3 sem resposta abrem o disjuntor.
        val primeiro = MetadataRepairer(biblioteca, LookupQueCai(comRede = 4), EnriquecedorFake(), memoria = memoria)
            .repairAll { _, _ -> }
        assertTrue(primeiro.pendentes > 0)

        // Outra instancia = o app foi fechado e aberto de novo.
        val lookup = LookupQueCai(comRede = 100)
        MetadataRepairer(biblioteca, lookup, EnriquecedorFake(), memoria = memoria).repairAll { _, _ -> }

        // Cada faixa gasta 2 consultas (o titulo e o titulo sem o numero do fim):
        // as 4 respondidas cobriram as faixas 1 e 2, que nao voltam.
        val faixas = lookup.titulos.filter { it.matches(Regex("Faixa \\d+")) }
        assertEquals((3..10).map { "Faixa $it" }, faixas)
    }

    @Test
    fun `rodada completa esquece as conferidas`() = runTest {
        val memoria = MemoriaDoReparoEmMemoria()
        MetadataRepairer(BibliotecaFake(itens(3)), LookupQueCai(comRede = 100), EnriquecedorFake(), memoria = memoria)
            .repairAll { _, _ -> }

        assertEquals(emptySet<String>(), memoria.conferidos())
    }

    /** Sem internet no celular nao ha o que esperar: pausa antes da primeira busca. */
    @Test
    fun `sem internet pausa na primeira faixa sem buscar`() = runTest {
        val lookup = LookupQueCai(comRede = 100)

        val resumo = MetadataRepairer(
            BibliotecaFake(itens(10)), lookup, EnriquecedorFake(),
            memoria = MemoriaDoReparoEmMemoria(),
            conectividade = object : Conectividade { override fun temInternet() = false },
        ).repairAll { _, _ -> }

        assertEquals(0, lookup.titulos.size)
        assertEquals(10, resumo.pendentes)
    }
}
