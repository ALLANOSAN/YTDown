package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Excluir" no menu de segurar a musica da Biblioteca: apaga do celular e do
 * app. O "Excluir" que ja existia (tela Downloads) tirava a linha do banco
 * ANTES de apagar o arquivo e ignorava a falha — o arquivo ficava no celular e
 * voltava na proxima varredura — e nao sabia apagar arquivo de pasta escolhida
 * pelo seletor do Android (SAF), que e a maior parte da biblioteca.
 */
class ExclusaoDeMusicaTest {

    private class ApagadorFake(private val consegue: Boolean = true) : ApagadorDeArquivo {
        val apagados = mutableListOf<Pair<String, ComoApagar>>()
        override suspend fun apagar(caminho: String, como: ComoApagar): Boolean {
            apagados.add(caminho to como)
            return consegue
        }
    }

    private class RegistroFake : RegistroDaBiblioteca {
        val removidos = mutableListOf<String>()
        override suspend fun remover(id: String) {
            removidos.add(id)
        }
    }

    private fun musica(exportado: String?, saida: String = "/storage/emulated/0/Music/YTDown") = DownloadItemEntity(
        id = "m1", url = "u", title = "Creed", outputPath = saida, status = "completed", progress = 1.0,
        exportedPath = exportado,
    )

    private val saf = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FYTDown/document/primary%3AMusic%2FYTDown%2Fnull%20-%20YTDown%20-%20Petra%20-%20Creed.m4a"

    @Test
    fun `arquivo do seletor de pastas e apagado como documento`() = runTest {
        val apagador = ApagadorFake()
        val registro = RegistroFake()

        val r = ExclusaoDeMusica(apagador, registro).excluir(musica(saf))

        assertEquals(ExclusaoDeMusica.Resultado.EXCLUIDA, r)
        assertEquals(listOf(saf to ComoApagar.DOCUMENTO), apagador.apagados)
        assertEquals(listOf("m1"), registro.removidos)
    }

    @Test
    fun `arquivo do MediaStore e apagado pelo MediaStore`() = runTest {
        val apagador = ApagadorFake()

        ExclusaoDeMusica(apagador, RegistroFake()).excluir(musica("content://media/external_primary/audio/media/114601"))

        assertEquals(ComoApagar.MEDIASTORE, apagador.apagados.single().second)
    }

    @Test
    fun `falhou apagar o arquivo nao tira do app`() = runTest {
        val registro = RegistroFake()

        val r = ExclusaoDeMusica(ApagadorFake(consegue = false), registro).excluir(musica(saf))

        assertEquals(ExclusaoDeMusica.Resultado.FALHOU, r)
        assertTrue(registro.removidos.isEmpty())
    }

    @Test
    fun `pasta de destino nunca e apagada`() = runTest {
        // outputPath guarda a PASTA de destino; sem arquivo exportado nao ha o que apagar.
        val apagador = ApagadorFake()
        val registro = RegistroFake()

        val r = ExclusaoDeMusica(apagador, registro).excluir(musica(exportado = null))

        assertTrue(apagador.apagados.none { it.first == "/storage/emulated/0/Music/YTDown" })
        assertEquals(ExclusaoDeMusica.Resultado.EXCLUIDA, r)
        assertEquals(listOf("m1"), registro.removidos)
    }

    @Test
    fun `arquivo comum e apagado pelo caminho`() = runTest {
        val apagador = ApagadorFake()

        ExclusaoDeMusica(apagador, RegistroFake()).excluir(musica(exportado = null, saida = "/storage/emulated/0/Music/faixa.m4a"))

        assertEquals(listOf("/storage/emulated/0/Music/faixa.m4a" to ComoApagar.ARQUIVO), apagador.apagados)
    }
}
