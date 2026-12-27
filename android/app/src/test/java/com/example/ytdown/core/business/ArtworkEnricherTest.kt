package com.example.ytdown.core.business

import com.example.ytdown.core.artwork.ArtworkCacheManager
import com.example.ytdown.core.domain.ExitCode
import com.example.ytdown.core.domain.FilePath
import com.example.ytdown.core.domain.MediaMetadata
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.BuscaDeGravacao
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * O "botao Capas" reconsulta o MusicBrainz item a item e regrava a capa no
 * arquivo. As tres coisas externas — MusicBrainz, fontes de capa e a escrita de
 * tag pelo Chaquopy — entram por porta; o cache de artwork e o REAL, porque e
 * so sistema de arquivos e o Robolectric fornece um cacheDir de verdade.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class ArtworkEnricherTest {

    private class LookupFake(private val porTitulo: Map<String, MusicBrainzRecording?>) :
        RecordingLookup {
        val consultas = mutableListOf<Pair<String, String>>()
        override suspend fun buscar(title: String, artist: String): MusicBrainzRecording? {
            consultas.add(title to artist)
            return porTitulo[title]
        }
    }

    private class FonteDeCapaFake(
        private val porRelease: ByteArray? = null,
        private val alternativa: ByteArray? = null,
        private val artista: ByteArray? = null,
    ) : CoverSource {
        override suspend fun capaDoRelease(releaseGroupId: String?, releaseId: String?) = porRelease
        override suspend fun capaAlternativa(artist: String, album: String, title: String) =
            alternativa
        override suspend fun fotoDoArtista(artistId: String): ByteArray? = artista
    }

    private class EscritorFake(private val sucesso: Boolean = true) : TagWriter {
        val gravacoes = mutableListOf<Triple<String, String, String?>>()
        override suspend fun gravar(
            path: String,
            title: String,
            artist: String,
            album: String,
            year: String?,
            albumArt: String?,
            trackNumber: String?,
            discNumber: String?,
        ): Boolean {
            gravacoes.add(Triple(path, album, albumArt))
            return sucesso
        }
    }

    /** A escrita SAF (copia → Mutagen → devolve na URI) não entra pelo TagWriter. */
    private class ReescritorFake(private val sucesso: Boolean = true) : TagRewriter {
        val chamadas = mutableListOf<Pair<String, String>>()
        override suspend fun reescrever(
            path: FilePath,
            metadata: MediaMetadata,
            exportedPath: String?,
            artworkUrl: String?,
        ): ExitCode {
            chamadas.add(path.value to (exportedPath ?: path.value))
            return if (sucesso) ExitCode(0) else ExitCode(1)
        }
    }

    private lateinit var cache: ArtworkCacheManager
    private lateinit var arquivoDeAudio: File

    private val capaCerta = byteArrayOf(1, 2, 3, 4)
    private val capaDaColetanea = byteArrayOf(9, 9, 9, 9)

    @Before
    fun preparar() {
        val ctx: android.content.Context = RuntimeEnvironment.getApplication()
        cache = ArtworkCacheManager(ctx)
        arquivoDeAudio = File(ctx.cacheDir, "faixa.m4a").apply { writeBytes(byteArrayOf(0)) }
    }

    private fun item() = faixaConcluida(
        id = "1", url = "https://youtu.be/x", title = "Love on the Line", outputPath = arquivoDeAudio.absolutePath,
        artist = "Whitecross",
        // Album errado gravado pelo codigo antigo, que pegava releases[0].
        album = "Heavy Righteous Metal",
        albumArtPath = "/cache/antigo.jpg",
    )

    private suspend fun varrer(
        biblioteca: BibliotecaDeAudio,
        lookup: RecordingLookup,
        capas: CoverSource,
        escritor: TagWriter,
        reescritor: TagRewriter = ReescritorFake(),
    ) = ArtworkEnricher(biblioteca, lookup, capas, escritor, reescritor, cache).enrichAll { _, _ -> }

    /**
     * A quebra que este teste pega: seguir em frente sem resposta do MusicBrainz
     * monta a chave de cache com o album ANTIGO, acerta a entrada envenenada e
     * regrava a capa da coletanea no arquivo, contando como sucesso. Numa
     * varredura de centenas de itens a 1 req/s isso acontece muitas vezes.
     */
    @Test
    fun `MusicBrainz mudo nao regrava a capa antiga do cache`() = runTest {
        // Cache envenenado: capa da coletanea sob a chave do album errado.
        cache.saveToAlbumCache(cache.getCacheKey("Whitecross", "Heavy Righteous Metal"), capaDaColetanea)
        val biblioteca = BibliotecaFake(listOf(item()))
        val escritor = EscritorFake()

        val resultado = varrer(biblioteca, LookupFake(mapOf("Love on the Line" to null)), FonteDeCapaFake(), escritor)

        assertEquals("nada pode ter sido gravado no arquivo", 0, escritor.gravacoes.size)
        assertEquals("o item nao pode contar como atualizado", 0, resultado.atualizados)
        assertEquals(1, resultado.pulados)
    }

    /**
     * A quebra que este teste pega: usar o album do banco em vez do album que o
     * MusicBrainz devolve faz a chave do cache continuar apontando para a capa
     * da coletanea, mesmo com a busca respondendo certo.
     */
    @Test
    fun `album corrigido pelo MusicBrainz grava a capa nova no arquivo`() = runTest {
        cache.saveToAlbumCache(cache.getCacheKey("Whitecross", "Heavy Righteous Metal"), capaDaColetanea)
        val biblioteca = BibliotecaFake(listOf(item()))
        val escritor = EscritorFake()
        val mb = gravacao(
            "Love on the Line", "Whitecross", "Love on the Line",
            releaseId = "1e35af1d-3a76-4d9f-ac08-51589031276f",
            releaseGroupId = "6ee6832e-69d5-4e57-8f8c-96fbb67283bf",
            artistId = "51f24fe4-6cb7-477a-a6ed-6be19abf99bb",
        )

        val resultado = varrer(
            biblioteca,
            LookupFake(mapOf("Love on the Line" to mb)),
            FonteDeCapaFake(porRelease = capaCerta),
            escritor,
        )

        assertEquals(1, escritor.gravacoes.size)
        val (caminho, album, capa) = escritor.gravacoes.single()
        assertEquals(arquivoDeAudio.absolutePath, caminho)
        assertEquals("Love on the Line", album)
        assertTrue("a capa gravada tem de ser a nova", capa != null)
        assertEquals(capaCerta.toList(), File(capa!!).readBytes().toList())
        assertEquals(1, resultado.atualizados)
        assertEquals("Love on the Line", biblioteca.atualizados.single().album)
    }

    /**
     * A quebra que este teste pega: contar como sucesso um item para o qual
     * nenhuma fonte devolveu capa. O contador e o unico retorno que a tela de
     * ajustes mostra — inflado, ele esconde que a varredura nao achou nada.
     */
    @Test
    fun `sem capa em nenhuma fonte o arquivo nao e tocado`() = runTest {
        val biblioteca = BibliotecaFake(listOf(item()))
        val escritor = EscritorFake()
        val mb = gravacao("Love on the Line", "Whitecross", "Love on the Line")

        val lookup = LookupFake(mapOf("Love on the Line" to mb))

        val resultado = varrer(biblioteca, lookup, FonteDeCapaFake(porRelease = null, alternativa = null), escritor)

        assertEquals(0, escritor.gravacoes.size)
        assertEquals(0, resultado.atualizados)
        // Sem estas duas, um enrichAll que nao faz nada tambem passaria: e
        // preciso provar que o item foi consultado e classificado como pulado,
        // nao simplesmente ignorado.
        assertEquals(1, lookup.consultas.size)
        // Nao e "ja estava completa": a tela dizia isso de faixa que ficou sem capa.
        assertEquals(0, resultado.pulados)
        assertEquals(1, resultado.semCapa)
        assertNull(biblioteca.atualizados.firstOrNull()?.albumArtPath)
    }

    /**
     * A quebra que este teste pega: parar no Cover Art Archive. Boa parte do
     * catalogo cristao dos anos 80 nao tem capa no CAA, e sem o fallback esses
     * discos ficariam sem capa nenhuma mesmo com o album identificado.
     */
    @Test
    fun `cai para a fonte alternativa quando o Cover Art Archive nao tem`() = runTest {
        val biblioteca = BibliotecaFake(listOf(item()))
        val escritor = EscritorFake()
        val mb = gravacao("Love on the Line", "Whitecross", "Love on the Line")

        varrer(
            biblioteca,
            LookupFake(mapOf("Love on the Line" to mb)),
            FonteDeCapaFake(porRelease = null, alternativa = capaCerta),
            escritor,
        )

        val capa = escritor.gravacoes.single().third
        assertEquals(capaCerta.toList(), File(capa!!).readBytes().toList())
    }

    /**
     * A quebra que este teste pega: gravar a foto do artista dentro do arquivo
     * de audio. Ela e arte de artista, nao capa de album — embutida no APIC ela
     * substituiria a capa e todo player mostraria a foto da banda no lugar do
     * disco. Vai so para o cache e para o banco.
     */
    @Test
    fun `foto do artista vai para o banco mas nunca para o arquivo`() = runTest {
        val biblioteca = BibliotecaFake(listOf(item()))
        val escritor = EscritorFake()
        val fotoDaBanda = byteArrayOf(7, 7, 7)
        val mb = gravacao(
            "Love on the Line", "Whitecross", "Love on the Line",
            releaseGroupId = "6ee6832e-69d5-4e57-8f8c-96fbb67283bf",
            artistId = "51f24fe4-6cb7-477a-a6ed-6be19abf99bb",
        )

        varrer(
            biblioteca,
            LookupFake(mapOf("Love on the Line" to mb)),
            FonteDeCapaFake(porRelease = capaCerta, artista = fotoDaBanda),
            escritor,
        )

        val gravadoNoArquivo = File(escritor.gravacoes.single().third!!).readBytes().toList()
        assertEquals("o arquivo tem de receber a capa, nao a foto", capaCerta.toList(), gravadoNoArquivo)

        val fotoNoBanco = biblioteca.atualizados.single().artistArtPath
        assertEquals(fotoDaBanda.toList(), File(fotoNoBanco!!).readBytes().toList())
    }

    /**
     * A quebra que este teste pega: tratar arquivo sumido como item normal.
     * Alem de contar errado, gastaria uma requisicao do MusicBrainz — limitado
     * a 1 por segundo — num arquivo que nao existe mais.
     */
    @Test
    fun `arquivo que sumiu do disco conta como falha e nao consulta a rede`() = runTest {
        val sumido = item().copy(outputPath = "/nao/existe/faixa.m4a")
        val biblioteca = BibliotecaFake(listOf(sumido))
        val lookup = LookupFake(emptyMap())
        val escritor = EscritorFake()

        val resultado = varrer(biblioteca, lookup, FonteDeCapaFake(), escritor)

        assertEquals(1, resultado.falhas)
        assertEquals(0, resultado.pulados)
        assertEquals("nao pode gastar requisicao com arquivo sumido", 0, lookup.consultas.size)
    }

    /**
     * A quebra que este teste pega: deixar a excecao de um item subir. Numa
     * varredura de centenas de faixas isso aborta tudo no primeiro arquivo
     * problematico e as faixas seguintes nunca sao processadas.
     */
    @Test
    fun `falha em um item nao interrompe a varredura`() = runTest {
        val bom = item().copy(id = "2", title = "Enough Is Enough")
        val biblioteca = BibliotecaFake(listOf(item(), bom))
        val escritor = EscritorFake()
        val mb = gravacao(
            "Enough Is Enough", "Whitecross", "Whitecross",
            releaseGroupId = "d5db8fca-4f67-309d-a75a-57686f28e819",
        )
        val lookup = object : RecordingLookup {
            override suspend fun buscar(title: String, artist: String): MusicBrainzRecording? {
                if (title == "Love on the Line") error("MusicBrainz devolveu lixo")
                return mb
            }
        }

        val resultado = varrer(biblioteca, lookup, FonteDeCapaFake(porRelease = capaCerta), escritor)

        assertEquals(1, resultado.falhas)
        assertEquals("a faixa seguinte tem de ser processada", 1, resultado.atualizados)
        assertEquals("Whitecross", escritor.gravacoes.single().second)
    }

    /**
     * A quebra que este teste pega: desistir quando a busca com artista nao
     * acha. O artista gravado no arquivo costuma divergir do MusicBrainz
     * ("Whitecross " com espaco, grafia alternativa), e a busca so por titulo
     * recupera o caso. O guard de artista impede aceitar musica homonima de
     * outra banda — e compara normalizado, senao apostrofo tipografico e caixa
     * rejeitariam o match certo.
     */
    @Test
    fun `sem resultado com artista, busca so por titulo e confere o artista`() = runTest {
        val biblioteca = BibliotecaFake(listOf(item()))
        val escritor = EscritorFake()
        val mb = gravacao(
            "Love on the Line",
            // Caixa diferente de proposito: o guard tem de aceitar.
            "WHITECROSS",
            "Love on the Line",
            releaseGroupId = "6ee6832e-69d5-4e57-8f8c-96fbb67283bf",
        )
        val lookup = object : RecordingLookup {
            val consultas = mutableListOf<Pair<String, String>>()
            override suspend fun buscar(title: String, artist: String): MusicBrainzRecording? {
                consultas.add(title to artist)
                return if (artist.isBlank()) mb else null
            }
        }

        val resultado = varrer(biblioteca, lookup, FonteDeCapaFake(porRelease = capaCerta), escritor)

        assertEquals(listOf("Whitecross", ""), lookup.consultas.map { it.second })
        assertEquals(1, resultado.atualizados)
        assertEquals("Love on the Line", escritor.gravacoes.single().second)
    }

    /**
     * A quebra que este teste pega: aceitar o resultado da busca por titulo sem
     * conferir o artista. "Love on the Line" existe em varias bandas — sem o
     * guard o arquivo receberia a capa do disco de outro artista.
     */
    @Test
    fun `busca so por titulo e recusada quando o artista diverge`() = runTest {
        val biblioteca = BibliotecaFake(listOf(item()))
        val escritor = EscritorFake()
        val deOutraBanda = gravacao("Love on the Line", "Def Leppard", "High'n'Dry", releaseGroupId = "outro-grupo")
        val lookup = object : RecordingLookup {
            override suspend fun buscar(title: String, artist: String): MusicBrainzRecording? =
                if (artist.isBlank()) deOutraBanda else null
        }

        val resultado = varrer(biblioteca, lookup, FonteDeCapaFake(porRelease = capaCerta), escritor)

        assertEquals("nada pode ser gravado a partir de outra banda", 0, escritor.gravacoes.size)
        assertEquals(1, resultado.pulados)
    }
    /**
     * A quebra que este teste pega: ignorar arquivos do Storage Access Framework (SAF).
     * O Android 10+ retorna content:// para a pasta Music exportada pelo usuario.
     * Se o ArtworkEnricher usar File(caminho).exists(), o arquivo parecera ter
     * sumido e a varredura vai falhar, mesmo com a faixa tocando normalmente.
     */
    @Test
    fun `arquivos no formato SAF sao processados corretamente`() = runTest {
        val saf = item().copy(
            exportedPath = "content://com.android.providers.downloads.documents/document/123",
            outputPath = arquivoDeAudio.absolutePath
        )
        val biblioteca = BibliotecaFake(listOf(saf))
        val escritor = EscritorFake()
        val mb = gravacao(
            "Love on the Line", "Whitecross", "Love on the Line",
            releaseId = "1e35af1d-3a76-4d9f-ac08-51589031276f",
            releaseGroupId = "6ee6832e-69d5-4e57-8f8c-96fbb67283bf",
            artistId = "51f24fe4-6cb7-477a-a6ed-6be19abf99bb",
        )

        val resultado = varrer(
            biblioteca,
            LookupFake(mapOf("Love on the Line" to mb)),
            FonteDeCapaFake(porRelease = capaCerta),
            escritor,
        )

        assertEquals(0, resultado.falhas)
        assertEquals(1, resultado.atualizados)
        // O escritor Python (Mutagen) nao entende content://: a prova de que o
        // fallback funcionou e que ele recebeu o cache local, nao o SAF.
        assertEquals(arquivoDeAudio.absolutePath, escritor.gravacoes.single().first)
    }

    /**
     * O retorno do `gravar` era ignorado: Mutagen recusava o arquivo (SAF sem
     * copia interna, arquivo corrompido) e mesmo assim o banco recebia titulo,
     * album e capa novos, contando "atualizado". A biblioteca passava a mostrar
     * algo que o arquivo nao tem — outro player via as tags antigas.
     */
    @Test
    fun `escrita recusada pelo Mutagen nao atualiza a biblioteca`() = runTest {
        val biblioteca = BibliotecaFake(listOf(item()))
        val mb = gravacao(
            "Love on the Line", "Whitecross", "Love on the Line",
            releaseId = "1e35af1d-3a76-4d9f-ac08-51589031276f",
            releaseGroupId = "6ee6832e-69d5-4e57-8f8c-96fbb67283bf",
        )

        val resultado = varrer(
            biblioteca,
            LookupFake(mapOf("Love on the Line" to mb)),
            FonteDeCapaFake(porRelease = capaCerta),
            EscritorFake(sucesso = false),
        )

        assertEquals(0, resultado.atualizados)
        assertEquals(1, resultado.falhas)
        assertTrue(biblioteca.atualizados.isEmpty())
    }

    /**
     * A quebra que este teste pega: item que só existe como content:// (export do seletor de
     * pastas, sem cópia local). O mapeamento antigo mandava isso para null e contava como
     * falha antes de nem consultar o MusicBrainz, então "Capas" não regrava esses arquivos.
     */
    @Test
    fun `item que so existe como content é regravado pelo caminho SAF`() = runTest {
        val uri = "content://com.android.providers.downloads.documents/document/123"
        val biblioteca = BibliotecaFake(listOf(item().copy(outputPath = uri, exportedPath = null)))
        val escritor = EscritorFake()
        val reescritor = ReescritorFake()
        val mb = gravacao(
            "Love on the Line", "Whitecross", "Love on the Line",
            releaseId = "1e35af1d-3a76-4d9f-ac08-51589031276f",
            releaseGroupId = "6ee6832e-69d5-4e57-8f8c-96fbb67283bf",
        )

        val resultado = varrer(
            biblioteca,
            LookupFake(mapOf("Love on the Line" to mb)),
            FonteDeCapaFake(porRelease = capaCerta),
            escritor,
            reescritor,
        )

        assertEquals("o arquivo SAF não pode ir pelo escritor de caminho", 0, escritor.gravacoes.size)
        assertEquals(listOf(uri to uri), reescritor.chamadas)
        assertEquals(1, resultado.atualizados)
        assertEquals(0, resultado.falhas)
        assertEquals("a biblioteca recebe o resultado", 1, biblioteca.atualizados.size)
    }

    /** Servidor fora: a varredura de capas também para depois de 3 seguidas. */
    @Test
    fun `MusicBrainz fora do ar pausa a varredura de capas`() = runTest {
        val itens = (1..6).map { item().copy(id = "$it", title = "Faixa $it") }
        var consultas = 0
        val fora = object : RecordingLookup {
            override suspend fun buscar(title: String, artist: String): MusicBrainzRecording? = null
            override suspend fun consultar(title: String, artist: String): BuscaDeGravacao {
                consultas++
                return BuscaDeGravacao.SemResposta
            }
        }

        val resultado = varrer(BibliotecaFake(itens), fora, FonteDeCapaFake(), EscritorFake())

        assertEquals("sem resposta nao tenta a busca so por titulo", 3, consultas)
        assertEquals(3, resultado.semResposta)
        assertEquals(3, resultado.pendentes)
    }
}
