package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.BuscaDeGravacao
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * O botao "Reparar Tags" pulava todo item que parecesse limpo e tivesse capa.
 * Faixa gravada com album de coletanea cai exatamente nesse caso — "Heavy
 * Righteous Metal" e string limpa e o item tem capa (a da coletanea) — entao o
 * botao nunca a reparava, por mais vezes que fosse rodado.
 */
class MetadataRepairerTest {

    private class LookupFake(private val resposta: MusicBrainzRecording?) : RecordingLookup {
        override suspend fun buscar(title: String, artist: String) = resposta
    }

    private val arquivo: File = File.createTempFile("faixa", ".m4a").apply { deleteOnExit() }

    private fun item() = faixaConcluida(
        id = "1", url = "https://youtu.be/x", title = "Love on the Line", outputPath = arquivo.absolutePath,
        artist = "Whitecross",
        // Album de coletanea gravado pelo codigo antigo, que pegava releases[0].
        album = "Heavy Righteous Metal",
        albumArtPath = "/cache/capa-da-coletanea.jpg",
    )

    private val albumDeVerdade = gravacao(
        "Love on the Line", "Whitecross", "Love on the Line",
        releaseId = "1e35af1d-3a76-4d9f-ac08-51589031276f",
        releaseGroupId = "6ee6832e-69d5-4e57-8f8c-96fbb67283bf",
        artistId = "51f24fe4-6cb7-477a-a6ed-6be19abf99bb",
    )

    private suspend fun reparar(
        itens: List<DownloadItemEntity>,
        lookup: RecordingLookup,
        enriquecedor: EnriquecedorDeItem = EnriquecedorFake(),
    ) = MetadataRepairer(BibliotecaFake(itens), lookup, enriquecedor, arquivos = ArquivosFake()).repairAll { _, _ -> }

    /**
     * A quebra que este teste pega: o guard antigo (`needsMetadataRepair`) da o
     * item como pronto porque as strings estao limpas e ha capa. So a comparacao
     * com o album que o MusicBrainz devolve revela a coletanea.
     */
    @Test
    fun `item com album de coletanea e reparado em vez de pulado`() = runTest {
        val enriquecedor = EnriquecedorFake()

        val resumo = reparar(listOf(item()), LookupFake(albumDeVerdade), enriquecedor)

        assertEquals(listOf("Love on the Line"), enriquecedor.titulos)
        assertEquals(1, resumo.repaired)
        assertEquals(0, resumo.skipped)
    }

    /**
     * A quebra que este teste pega: reparar a partir do silencio da API. Sob
     * rate limit — inevitavel numa varredura longa — isso reescreveria itens
     * sobre os quais nao se sabe nada.
     */
    @Test
    fun `MusicBrainz mudo preserva o item limpo`() = runTest {
        val enriquecedor = EnriquecedorFake()
        val jaCerto = item().copy(album = "Love on the Line")

        val resumo = reparar(listOf(jaCerto), LookupFora(), enriquecedor)

        assertEquals(0, enriquecedor.titulos.size)
        // Silencio nao e "ja estava completo": contado como skipped, a tela
        // dizia "Nada a fazer: as N musicas ja tem tags e capa" justamente
        // quando o MusicBrainz nao respondeu e nada foi conferido.
        assertEquals(0, resumo.skipped)
        assertEquals(1, resumo.semResposta)
    }

    /** Responde so para o par (artista, titulo) certo, como o MusicBrainz. */
    private class LookupPorArtista(
        private val artista: String,
        private val titulo: String,
        private val resposta: MusicBrainzRecording,
    ) : RecordingLookup {
        override suspend fun buscar(title: String, artist: String) =
            resposta.takeIf { artist == artista && title == titulo }
    }

    /**
     * Visto no aparelho: o canal "David Carvalho" gravado como artista de
     * faixas do Fruto Sagrado. A busca com o artista errado volta vazia e o
     * reparo desistia para sempre; o titulo ainda dizia quem era o artista.
     */
    @Test
    fun `artista errado e corrigido pelo artista que o titulo traz`() = runTest {
        val enriquecedor = EnriquecedorFake(completa = false)
        val doCanal = item().copy(
            title = "Fruto Sagrado - O Impossivel",
            artist = "David Carvalho",
            album = "",
        )
        val certo = gravacao("O Impossível", "Fruto Sagrado", "O Segredo")

        val resumo = reparar(listOf(doCanal), LookupPorArtista("Fruto Sagrado", "O Impossivel", certo), enriquecedor)

        assertEquals(1, resumo.repaired)
        assertEquals(listOf<String?>("Fruto Sagrado"), enriquecedor.artistas)
        assertEquals(listOf<String?>("O Impossivel"), enriquecedor.titulos)
    }

    /** Servidor fora do ar: toda consulta volta sem resposta. */
    private class LookupFora : RecordingLookup {
        var consultas = 0
        override suspend fun buscar(title: String, artist: String): MusicBrainzRecording? = null
        override suspend fun consultar(title: String, artist: String): BuscaDeGravacao {
            consultas++
            return BuscaDeGravacao.SemResposta
        }
    }

    private fun itens(n: Int) = (1..n).map { item().copy(id = "$it", title = "Faixa $it") }

    /**
     * Medido em 2026-12-01: 503 por minutos. Cada faixa gastava ~15 s de
     * retentativas, e 700 faixas viravam horas de botao travado para no fim
     * nao conferir nada. Depois de 3 sem resposta seguidas, para.
     */
    @Test
    fun `MusicBrainz fora do ar pausa o reparo e diz quantas ficaram`() = runTest {
        val lookup = LookupFora()

        val resumo = reparar(itens(10), lookup)

        assertEquals(3, lookup.consultas)
        assertEquals(3, resumo.semResposta)
        assertEquals(7, resumo.pendentes)
    }

    /** Faixa que o MusicBrainz nao conhece nao e sinal de servidor fora. */
    @Test
    fun `nao encontrada nao pausa o reparo`() = runTest {
        val resumo = reparar(itens(5), LookupFake(null))

        assertEquals(0, resumo.pendentes)
        assertEquals(0, resumo.semResposta)
        assertEquals(5, resumo.naoEncontradas)
    }

    /**
     * 275 faixas do aparelho com album_artist vazio: o album delas ja esta
     * certo, entao o reparo as pula e o campo nunca era preenchido. Player
     * que agrupa por artista do album separava o disco.
     */
    @Test
    fun `item pulado por estar certo ganha o artista do album`() = runTest {
        val enriquecedor = EnriquecedorFake()
        val jaCerto = item().copy(album = "Love on the Line")

        reparar(listOf(jaCerto), LookupFake(albumDeVerdade), enriquecedor)

        assertEquals(0, enriquecedor.titulos.size)
        assertEquals(listOf(arquivo.absolutePath), enriquecedor.completados)
    }

    @Test
    fun `item reescrito nao precisa da passada extra do artista do album`() = runTest {
        val enriquecedor = EnriquecedorFake()

        reparar(listOf(item()), LookupFake(albumDeVerdade), enriquecedor)

        assertEquals(1, enriquecedor.titulos.size)
        assertEquals(0, enriquecedor.completados.size)
    }

    /** Busca so acha a faixa pelo titulo limpo, como o MusicBrainz real. */
    @Test
    fun `titulo com nome de arquivo e buscado limpo e reescrito`() = runTest {
        val enriquecedor = EnriquecedorFake(completa = false)
        val sujo = item().copy(
            title = "Leviticus - I'm A Believer",
            artist = "Leviticus",
            album = "Setting Fire To The Earth",
        )
        val certo = gravacao("I'm a Believer", "Leviticus", "Setting Fire To The Earth")

        val resumo = reparar(listOf(sujo), LookupPorArtista("Leviticus", "I'm A Believer", certo), enriquecedor)

        // Album igual nao basta para pular: o titulo gravado ainda e lixo.
        assertEquals(1, resumo.repaired)
        assertEquals(listOf<String?>("I'm A Believer"), enriquecedor.titulos)
    }

    /** "Petra Thorns": a banda grudada no titulo, sem hifen (visto no aparelho). */
    @Test
    fun `banda grudada sem hifen sai do titulo quando a busca normal falha`() = runTest {
        val enriquecedor = EnriquecedorFake(completa = false)
        val grudado = item().copy(title = "Petra Thorns", artist = "Petra", album = "Hope")
        val certo = gravacao("Thorns", "Petra", "Hope")

        val resumo = reparar(listOf(grudado), LookupPorArtista("Petra", "Thorns", certo), enriquecedor)

        assertEquals(1, resumo.repaired)
        assertEquals(listOf<String?>("Thorns"), enriquecedor.titulos)
    }

    /** "Queen of Hearts" do Queen existe com o nome inteiro: nao pode virar "of Hearts". */
    @Test
    fun `titulo que comeca com o nome da banda e achado inteiro fica inteiro`() = runTest {
        val enriquecedor = EnriquecedorFake(completa = false)
        val inteiro = item().copy(title = "Queen of Hearts", artist = "Queen", album = "")
        val certo = gravacao("Queen of Hearts", "Queen", "Queen II")

        reparar(listOf(inteiro), LookupPorArtista("Queen", "Queen of Hearts", certo), enriquecedor)

        assertEquals(listOf<String?>("Queen of Hearts"), enriquecedor.titulos)
    }

    /** "All for One 1": numero sobrando do nome de arquivo. */
    @Test
    fun `numero sobrando no fim sai do titulo quando a busca normal falha`() = runTest {
        val enriquecedor = EnriquecedorFake(completa = false)
        val comNumero = item().copy(title = "All for One 1", artist = "Stryper", album = "Against the Law")
        val certo = gravacao("All for One", "Stryper", "Against the Law")

        val resumo = reparar(listOf(comNumero), LookupPorArtista("Stryper", "All for One", certo), enriquecedor)

        assertEquals(1, resumo.repaired)
        assertEquals(listOf<String?>("All for One"), enriquecedor.titulos)
    }

    /** "Song 2" do Blur existe com o numero: a primeira busca ja o acha. */
    @Test
    fun `titulo com numero que existe fica com o numero`() = runTest {
        val enriquecedor = EnriquecedorFake(completa = false)
        val song2 = item().copy(title = "Song 2", artist = "Blur", album = "")
        val certo = gravacao("Song 2", "Blur", "Blur")

        reparar(listOf(song2), LookupPorArtista("Blur", "Song 2", certo), enriquecedor)

        assertEquals(listOf<String?>("Song 2"), enriquecedor.titulos)
    }

    private class EnriquecedorQueGuardaGravacao : EnriquecedorDeItem {
        val gravacoes = mutableListOf<MusicBrainzRecording>()
        override suspend fun enriquecer(
            audioPath: String,
            title: String?,
            artist: String?,
            album: String?,
            downloadId: String?,
        ) = error("o reparo ja tem a gravacao: pesquisar de novo pode trazer outro album")

        override suspend fun enriquecerCom(
            audioPath: String,
            gravacao: MusicBrainzRecording,
            title: String?,
            artist: String?,
            album: String?,
            downloadId: String?,
        ) {
            gravacoes.add(gravacao)
        }
    }

    /**
     * Visto no aparelho: "Still Loving You" decidida com Love at First Sting e
     * gravada com Comeblack. O reparo pesquisava para decidir e o processador
     * pesquisava de novo para gravar — para faixa com 172 gravacoes no
     * MusicBrainz as duas respostas divergiam. Grava-se o que se decidiu.
     */
    @Test
    fun `grava a mesma gravacao que usou para decidir`() = runTest {
        val enriquecedor = EnriquecedorQueGuardaGravacao()

        val resumo = reparar(listOf(item()), LookupFake(albumDeVerdade), enriquecedor)

        assertEquals(1, resumo.repaired)
        assertEquals(listOf(albumDeVerdade), enriquecedor.gravacoes)
    }

    /** Responde as primeiras [ate] consultas e depois fica fora do ar. */
    private class LookupQueCai(private val ate: Int, private val resposta: MusicBrainzRecording) : RecordingLookup {
        var consultas = 0
        var fora = true
        override suspend fun buscar(title: String, artist: String): MusicBrainzRecording? = null
        override suspend fun consultar(title: String, artist: String): BuscaDeGravacao {
            consultas++
            return if (consultas <= ate || !fora) BuscaDeGravacao.Encontrada(resposta) else BuscaDeGravacao.SemResposta
        }
    }

    /**
     * Visto no aparelho: o MusicBrainz caiu duas vezes perto da faixa 458 de
     * 722, e cada novo toque no botao recomecava do zero — meia hora so para
     * voltar ao mesmo ponto. Apertar de novo continua de onde parou.
     */
    @Test
    fun `depois da pausa o reparo continua de onde parou`() = runTest {
        val certos = (1..6).map { item().copy(id = "$it", title = "Love on the Line", album = "Love on the Line") }
        val lookup = LookupQueCai(ate = 2, resposta = albumDeVerdade)
        val reparo = MetadataRepairer(BibliotecaFake(certos), lookup, EnriquecedorFake(), arquivos = ArquivosFake())

        val primeira = reparo.repairAll { _, _ -> }
        assertEquals(true, primeira.pendentes > 0)

        lookup.fora = false
        val antes = lookup.consultas
        reparo.repairAll { _, _ -> }

        // As 2 ja conferidas nao sao consultadas de novo: so as 4 restantes.
        assertEquals(4, lookup.consultas - antes)
    }

    @Test
    fun `rodada completa sem pausa volta a conferir tudo na proxima`() = runTest {
        val certos = (1..3).map { item().copy(id = "$it", title = "Love on the Line", album = "Love on the Line") }
        val lookup = LookupQueCai(ate = 100, resposta = albumDeVerdade)
        val reparo = MetadataRepairer(BibliotecaFake(certos), lookup, EnriquecedorFake(), arquivos = ArquivosFake())

        reparo.repairAll { _, _ -> }
        reparo.repairAll { _, _ -> }

        assertEquals(6, lookup.consultas)
    }

    private class LookupQueAnota(private val gravacao: MusicBrainzRecording) : RecordingLookup {
        val consultas = mutableListOf<String>()
        override suspend fun buscar(title: String, artist: String) = gravacao
        override suspend fun consultar(title: String, artist: String, duracaoMs: Long?): BuscaDeGravacao {
            consultas += title
            return BuscaDeGravacao.Encontrada(gravacao)
        }
    }

    @Test
    fun `nome do arquivo exportado vem do resolver, nao do id do content uri`() = runTest {
        val arquivo = File.createTempFile("faixa", ".m4a").apply { deleteOnExit() }
        val exportado = "content://media/external/audio/media/42"
        val lookup = LookupQueAnota(gravacao("Blackout (MTV Unplugged)", "Artista", "Album"))

        MetadataRepairer(
            BibliotecaFake(listOf(faixaConcluida(
                id = "1", url = "https://youtu.be/x", title = "Blackout",
                outputPath = arquivo.absolutePath, artist = "Artista", album = "Album",
                exportedPath = exportado,
            ))),
            lookup,
            EnriquecedorFake(),
            arquivos = ArquivosFake(mapOf(exportado to "Blackout (MTV Unplugged).m4a")),
        ).repairAll { _, _ -> }

        // Com o id do documento no lugar do nome, a marca "(MTV Unplugged)" se perdia.
        assertEquals("Blackout (MTV Unplugged)", lookup.consultas.first())
    }
}

/** Nome real do arquivo (incluindo `content://`, que o URI não traz) — o que a produção injeta. */
internal class ArquivosFake(private val nomes: Map<String, String> = emptyMap()) : ArquivosDeAudio {
    override fun nomeAtual(caminho: String): String? =
        nomes[caminho] ?: if (caminho.startsWith("content://")) null else File(caminho).takeIf { it.isFile }?.name
    override fun nomesNaPasta(caminho: String) = emptySet<String>()
    override fun renomear(caminho: String, novoNome: String) = null
}
