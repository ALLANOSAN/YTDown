package com.example.ytdown.ui

import com.example.ytdown.core.business.AplicadorDeCandidato
import com.example.ytdown.core.business.FonteDeCandidatos
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.CandidatoDeAlbum
import com.example.ytdown.services.TipoDeLancamento
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Correcao de uma faixa escolhendo o album: o "Correcao Inteligente" so
 * rodava o picker de novo — quando ele errava, errava de novo, e a unica
 * saida era digitar o album a mao e ficar sem ano, faixa e capa.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CorrecaoDeFaixaViewModelTest {

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val faixa = DownloadItemEntity(
        id = "42",
        url = "https://youtu.be/x",
        title = "Scorpions - Send Me an Angel (Official Video)",
        outputPath = "/musica/angel.m4a",
        status = "completed",
        progress = 1.0,
        artist = "Scorpions",
        album = "Send Me an Angel / Wind of Change",
    )

    private fun candidato(album: String, sugerido: Boolean = false) = CandidatoDeAlbum(
        recordingId = "rec-$album",
        releaseId = "rel-$album",
        releaseGroupId = "rg-$album",
        titulo = "Send Me an Angel",
        artista = "Scorpions",
        artistaId = "c3cceeed",
        album = album,
        ano = "1990",
        tipo = if (sugerido) TipoDeLancamento.ALBUM else TipoDeLancamento.SINGLE,
        sugerido = sugerido,
    )

    private class FonteFake(private val resposta: List<CandidatoDeAlbum>?) : FonteDeCandidatos {
        val buscas = mutableListOf<Pair<String, String>>()
        override suspend fun candidatos(title: String, artist: String): List<CandidatoDeAlbum>? {
            buscas += title to artist
            return resposta
        }
        override suspend fun gravacao(candidato: CandidatoDeAlbum) = MusicBrainzRecording(
            title = candidato.titulo,
            artist = candidato.artista,
            album = candidato.album,
            releaseId = candidato.releaseId,
            releaseGroupId = candidato.releaseGroupId,
            artistId = candidato.artistaId,
            year = candidato.ano,
            trackNumber = "3",
        )
    }

    private class AplicadorFake(private val ok: Boolean = true) : AplicadorDeCandidato {
        val aplicados = mutableListOf<Pair<String, MusicBrainzRecording>>()
        override suspend fun aplicar(item: DownloadItemEntity, gravacao: MusicBrainzRecording): Boolean {
            aplicados += item.id to gravacao
            return ok
        }
    }

    @Test
    fun `busca com titulo limpo e mostra as opcoes`() = runTest {
        val fonte = FonteFake(listOf(candidato("Crazy World", sugerido = true), candidato("Single")))
        val vm = CorrecaoDeFaixaViewModel(fonte, AplicadorFake())

        vm.abrir(faixa)

        // Sem o prefixo do artista nem a marcacao do YouTube: com eles a
        // frase Lucene nao casa.
        assertEquals(listOf("Send Me an Angel" to "Scorpions"), fonte.buscas)
        val estado = vm.estado.value as CorrecaoDeFaixaEstado.Opcoes
        assertEquals(listOf("Crazy World", "Single"), estado.candidatos.map { it.album })
    }

    @Test
    fun `escolher grava o lancamento escolhido na faixa`() = runTest {
        val aplicador = AplicadorFake()
        val vm = CorrecaoDeFaixaViewModel(FonteFake(listOf(candidato("Crazy World", true))), aplicador)
        vm.abrir(faixa)

        vm.escolher(candidato("Crazy World", true))

        assertEquals(1, aplicador.aplicados.size)
        val (id, gravacao) = aplicador.aplicados.single()
        assertEquals("42", id)
        assertEquals("Crazy World", gravacao.album)
        assertEquals("3", gravacao.trackNumber)
        val fim = vm.estado.value as CorrecaoDeFaixaEstado.Concluido
        assertTrue(fim.mensagem, fim.mensagem.contains("Crazy World"))
    }

    @Test
    fun `MusicBrainz sem resposta pede nova tentativa em vez de dizer que nao existe`() = runTest {
        val vm = CorrecaoDeFaixaViewModel(FonteFake(null), AplicadorFake())

        vm.abrir(faixa)

        val estado = vm.estado.value as CorrecaoDeFaixaEstado.Erro
        assertTrue(estado.mensagem, estado.mensagem.contains("tente de novo"))
    }

    @Test
    fun `nenhuma opcao e dito com clareza`() = runTest {
        val vm = CorrecaoDeFaixaViewModel(FonteFake(emptyList()), AplicadorFake())

        vm.abrir(faixa)

        assertTrue(vm.estado.value is CorrecaoDeFaixaEstado.SemOpcoes)
    }

    @Test
    fun `falha ao gravar vira erro e nao sucesso`() = runTest {
        val vm = CorrecaoDeFaixaViewModel(FonteFake(listOf(candidato("Crazy World", true))), AplicadorFake(ok = false))
        vm.abrir(faixa)

        vm.escolher(candidato("Crazy World", true))

        assertTrue(vm.estado.value is CorrecaoDeFaixaEstado.Erro)
    }
}
