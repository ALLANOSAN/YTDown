package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Botao "Renomear arquivos": o nome no disco passa a refletir as tags ja
 * corrigidas, sem sobrescrever outro arquivo e com o banco acompanhando —
 * senao o item da biblioteca aponta para um caminho que nao existe mais.
 */
class RenomeadorDeArquivosTest {

    private class BibliotecaFake(lista: List<DownloadItemEntity>) : BibliotecaDeAudio {
        val itens = lista.associateBy { it.id }.toMutableMap()
        override suspend fun itens(): List<DownloadItemEntity> = itens.values.toList()
        override suspend fun atualizar(item: DownloadItemEntity) {
            itens[item.id] = item
        }
    }

    /** Pasta unica em memoria: caminho = "pasta/nome". */
    private class ArquivosFake(vararg nomes: String) : ArquivosDeAudio {
        val nomes = nomes.toMutableSet()
        var falharRenomeacao = false

        override fun nomeAtual(caminho: String): String? =
            caminho.substringAfterLast('/').takeIf { it in nomes }

        override fun nomesNaPasta(caminho: String): Set<String> = nomes.toSet()

        override fun renomear(caminho: String, novoNome: String): String? {
            if (falharRenomeacao) return null
            nomes.remove(caminho.substringAfterLast('/'))
            nomes.add(novoNome)
            return "pasta/$novoNome"
        }
    }

    private fun item(id: String, title: String, artist: String?, arquivo: String, exportado: String? = null) =
        DownloadItemEntity(
            id = id,
            url = "https://youtu.be/$id",
            title = title,
            outputPath = arquivo,
            status = "completed",
            progress = 1.0,
            artist = artist,
            exportedPath = exportado,
        )

    @Test
    fun `renomeia pelo artista e titulo das tags e atualiza o banco`() = runTest {
        val biblioteca = BibliotecaFake(listOf(item("1", "Creed", "Petra", "pasta/null - YTDown - Petra - Creed.m4a")))
        val arquivos = ArquivosFake("null - YTDown - Petra - Creed.m4a")

        val resumo = RenomeadorDeArquivos(biblioteca, arquivos).renomear { _, _ -> }

        assertEquals(1, resumo.renomeados)
        assertTrue("Petra - Creed.m4a" in arquivos.nomes)
        assertEquals("pasta/Petra - Creed.m4a", biblioteca.itens["1"]?.outputPath)
    }

    @Test
    fun `arquivo exportado e renomeado no exportedPath`() = runTest {
        val biblioteca = BibliotecaFake(
            listOf(item("1", "Creed", "Petra", "/storage/Music/YTDown", exportado = "pasta/Petra - YTDown - Creed.m4a")),
        )
        val arquivos = ArquivosFake("Petra - YTDown - Creed.m4a")

        RenomeadorDeArquivos(biblioteca, arquivos).renomear { _, _ -> }

        assertEquals("pasta/Petra - Creed.m4a", biblioteca.itens["1"]?.exportedPath)
        assertEquals("/storage/Music/YTDown", biblioteca.itens["1"]?.outputPath)
    }

    @Test
    fun `nome ja certo nao e tocado`() = runTest {
        val arquivos = ArquivosFake("Petra - Creed.m4a")
        arquivos.falharRenomeacao = true // se tentasse renomear, contaria falha

        val resumo = RenomeadorDeArquivos(
            BibliotecaFake(listOf(item("1", "Creed", "Petra", "pasta/Petra - Creed.m4a"))),
            arquivos,
        ).renomear { _, _ -> }

        assertEquals(0, resumo.renomeados)
        assertEquals(1, resumo.jaCertos)
        assertEquals(0, resumo.falhas)
    }

    @Test
    fun `nao sobrescreve outro arquivo com o mesmo nome`() = runTest {
        val arquivos = ArquivosFake("Petra - Creed.m4a", "Petra - YTDown - Creed.m4a")

        RenomeadorDeArquivos(
            BibliotecaFake(listOf(item("2", "Creed", "Petra", "pasta/Petra - YTDown - Creed.m4a"))),
            arquivos,
        ).renomear { _, _ -> }

        assertEquals(setOf("Petra - Creed.m4a", "Petra - Creed (2).m4a"), arquivos.nomes)
    }

    @Test
    fun `arquivo sumido conta como sem arquivo e nao como falha`() = runTest {
        val resumo = RenomeadorDeArquivos(
            BibliotecaFake(listOf(item("1", "Creed", "Petra", "pasta/sumiu.m4a"))),
            ArquivosFake(),
        ).renomear { _, _ -> }

        assertEquals(1, resumo.semArquivo)
        assertEquals(0, resumo.falhas)
    }

    @Test
    fun `falha do provedor nao mexe no banco`() = runTest {
        val biblioteca = BibliotecaFake(listOf(item("1", "Creed", "Petra", "pasta/x - YTDown - Creed.m4a")))
        val arquivos = ArquivosFake("x - YTDown - Creed.m4a").apply { falharRenomeacao = true }

        val resumo = RenomeadorDeArquivos(biblioteca, arquivos).renomear { _, _ -> }

        assertEquals(1, resumo.falhas)
        assertEquals("pasta/x - YTDown - Creed.m4a", biblioteca.itens["1"]?.outputPath)
    }

    @Test
    fun `mensagem final diz o que aconteceu`() {
        assertEquals(
            "3 arquivo(s) renomeado(s) · 5 já estavam certos · 1 falha(s)",
            RenomeacaoSummary(renomeados = 3, jaCertos = 5, falhas = 1, semArquivo = 0).mensagem(),
        )
        assertEquals(
            "Nada a renomear: os 4 arquivos já seguem \"Artista - Título\"",
            RenomeacaoSummary(renomeados = 0, jaCertos = 4, falhas = 0, semArquivo = 0).mensagem(),
        )
    }
}
