package com.example.ytdown.core.business

import com.example.ytdown.core.artwork.AcaoDeReparo
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.BuscaDeGravacao
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Botão "Reparar Tags": reenriquece a biblioteca inteira pelo MediaImportProcessor (MusicBrainz,
 * capa, FanArt.tv, Mutagen, banco). O enrich.py antigo não trazia faixa, ano nem IDs de capa.
 */
@Singleton
class MetadataRepairer @Inject constructor(
    private val biblioteca: BibliotecaDeAudio,
    private val lookup: RecordingLookup,
    private val enriquecedor: EnriquecedorDeItem,
    private val nomes: NomesDoArtista? = null,
    /** Faixas já conferidas numa rodada que pausou: o MusicBrainz caiu duas vezes perto da 458 de 722. */
    private val memoria: MemoriaDoReparo = MemoriaDoReparoEmMemoria(),
    private val conectividade: Conectividade = SempreConectado,
    /** Nome real do arquivo. O `content://` exportado é um id de documento, não um caminho. */
    private val arquivos: ArquivosDeAudio,
) {

    suspend fun repairAll(onProgress: (Float, String) -> Unit): RepairSummary {
        val items = biblioteca.itens()
        if (items.isEmpty()) return RepairSummary(0, 0, 0, 0)
        var repaired = 0
        var failed = 0
        var skipped = 0
        var semArquivo = 0
        var semResposta = 0
        var naoEncontradas = 0
        // Faixas que o MusicBrainz recusou e o Discogs cobriu.
        var recusadasPeloMusicBrainz = 0
        var pendentes = 0
        val disjuntor = DisjuntorDoMusicBrainz()
        val conferidos = memoria.conferidos()

        for ((indice, item) in items.withIndex()) {
            onProgress((indice + 1) / items.size.toFloat(), "Processando: ${item.title}")
            if (item.id in conferidos) {
                skipped++
                continue
            }
            // Sem internet: pausa já. Esperar o disjuntor gastava ~17 s por faixa, três faixas, para nada.
            if (!conectividade.temInternet()) {
                pendentes = items.size - indice
                LocalLogger.warning("Sem internet — reparo pausado, $pendentes pendentes", tag = TAG)
                break
            }
            // SAF é suportado (o processador copia para temp): sem isso a biblioteca do seletor de
            // pastas era 100% recusada ("626 falharam").
            val targetPath = RepairTarget.caminhoParaEnriquecer(item)
            if (targetPath == null) {
                LocalLogger.debug(
                    "Arquivo inexistente: ${item.title} (out=${item.outputPath}, exp=${item.exportedPath})",
                    tag = TAG,
                )
                semArquivo++
                continue
            }

            // "Heavy Righteous Metal" é limpo e é coletânea: só comparando com o álbum do
            // MusicBrainz se sabe que a faixa está no disco errado.
            var titulo = MetadataUtils.tituloSemPrefixos(
                MetadataUtils.cleanFilenameTitle(item.title),
                item.artist,
                item.album,
            )
            // "Rez Band - The Main Event": prefixo com outro nome da banda. Só consulta quando sobra " - ".
            if (nomes != null && " - " in titulo && !item.artist.isNullOrBlank()) {
                titulo = MetadataUtils.tituloSemPrefixos(titulo, item.artist, item.album, nomes.outrosNomes(item.artist))
            }
            var artista = MetadataUtils.sanitizeArtist(item.artist)
            // Duração e marca de ao vivo separam versões de mesmo título: 19 faixas perderam o
            // "(MTV Unplugged)" no título, mas o nome do arquivo ainda tem.
            val duracao = runCatching { enriquecedor.duracaoMs(targetPath) }.getOrNull()
            val marca = MetadataUtils.marcaDeAoVivo(item.title) ?: MetadataUtils.marcaDeAoVivo(nomeDoArquivo(item))
            val tituloDaBusca = if (marca != null && MetadataUtils.marcaDeAoVivo(titulo) == null) "$titulo ($marca)" else titulo

            var mbResult: MusicBrainzRecording? = null
            var veioPorRecusa = false
            var semFonte = false
            var recusouSemAchado = false
            suspend fun consultar(tituloBusca: String, artistaBusca: String) =
                lookup.consultar(tituloBusca, artistaBusca, duracao).also { busca ->
                    disjuntor.registrar(busca)
                    when (busca) {
                        is BuscaDeGravacao.Encontrada -> {
                            mbResult = busca.gravacao
                            veioPorRecusa = busca.recusadoPeloMusicBrainz
                        }
                        BuscaDeGravacao.SemResposta -> semFonte = true
                        BuscaDeGravacao.RecusadaSemAchado -> recusouSemAchado = true
                        BuscaDeGravacao.NaoEncontrada -> Unit
                    }
                }

            // Artista errado não se corrige buscando com ele: o canal "David Carvalho" em faixas do
            // Fruto Sagrado voltava vazio para sempre, mas o título "Fruto Sagrado - ..." dizia quem era.
            var artistaCorrigido = false
            val primeira = consultar(tituloDaBusca, artista)
            if (primeira is BuscaDeGravacao.NaoEncontrada || primeira is BuscaDeGravacao.RecusadaSemAchado) {
                val doTitulo = MetadataUtils.guessArtistFromTitle(titulo)
                if (doTitulo != null &&
                    MetadataUtils.normalizeForMatch(doTitulo) != MetadataUtils.normalizeForMatch(artista)
                ) {
                    val semPrefixo = MetadataUtils.stripArtistPrefix(titulo, doTitulo)
                    if (consultar(semPrefixo, doTitulo) is BuscaDeGravacao.Encontrada) {
                        titulo = semPrefixo
                        artista = doTitulo
                        artistaCorrigido = true
                    }
                }
            }

            // Lixo de nome que só sai tentando: "Petra Thorns" (banda grudada) e "All for One 1".
            // Só como nova tentativa: "Queen of Hearts" e "Song 2" existem assim.
            if (mbResult == null && !semFonte) {
                for (tentativa in tentativasDeTitulo(titulo, artista)) {
                    if (consultar(tentativa, artista) is BuscaDeGravacao.Encontrada) titulo = tentativa
                    if (mbResult != null || semFonte) break
                }
            }

            // Recusa sem achado tambem nao prova que a faixa nao existe: fica para a proxima rodada.
            if (semFonte || (recusouSemAchado && mbResult == null)) {
                // Silêncio não é "já estava completo": contar como pulado dizia "Nada a fazer".
                LocalLogger.debug("Sem resposta do MusicBrainz: ${item.title}", tag = TAG)
                semResposta++
                // Servidor fora: cada faixa seguinte gastaria ~15 s de retentativa sem conferir nada.
                if (disjuntor.aberto) {
                    pendentes = items.size - indice - 1
                    LocalLogger.warning("MusicBrainz fora do ar — reparo pausado, $pendentes pendentes", tag = TAG)
                    break
                }
                continue
            }
            if (veioPorRecusa) recusadasPeloMusicBrainz++

            // Título com cara de nome de arquivo é reescrito mesmo com o álbum certo; senão
            // "Leviticus - I'm A Believer" ficava para sempre.
            val tituloLimpou = mbResult != null && titulo != item.title.trim()
            val acao = if (artistaCorrigido || tituloLimpou) {
                AcaoDeReparo.REESCREVER
            } else {
                ReparoDeTagsPolicy.decidir(
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    temCapa = item.albumArtPath != null,
                    albumDoMusicBrainz = mbResult?.album,
                )
            }
            if (acao == AcaoDeReparo.SEM_FONTE) {
                // O MusicBrainz respondeu e não conhece a faixa: nada a comparar.
                LocalLogger.debug("Nao encontrada no MusicBrainz: ${item.title}", tag = TAG)
                naoEncontradas++
                memoria.marcar(item.id)
                continue
            }
            if (acao == AcaoDeReparo.NADA) {
                LocalLogger.debug("Pulando ${item.title} — $acao", tag = TAG)
                // Álbum certo não é tag completa: 275 faixas sem artista do álbum, e "Let Me Fight"
                // sem ano e faixa enquanto "He's My Life", do mesmo disco, ganhava.
                try {
                    enriquecedor.completarArtistaDoAlbum(targetPath, mbResult)
                } catch (e: Exception) {
                    LocalLogger.error("Falha ao completar artista do album: ${item.title}", e, TAG)
                }
                skipped++
                memoria.marcar(item.id)
                continue
            }

            try {
                val albumConhecido = item.album?.trim()?.takeUnless { MetadataUtils.isUnknownMetadata(it) }
                val artistaConhecido = artista.takeIf { it.isNotBlank() }
                val decidida = mbResult
                if (decidida != null) {
                    // Grava o que se decidiu: pesquisar de novo trazia outro álbum ("Still Loving
                    // You" decidida com Love at First Sting e gravada com Comeblack).
                    enriquecedor.enriquecerCom(targetPath, decidida, titulo, artistaConhecido, albumConhecido, item.id)
                } else {
                    enriquecedor.enriquecer(targetPath, titulo, artistaConhecido, albumConhecido, item.id)
                }
                repaired++
                memoria.marcar(item.id)
            } catch (e: Exception) {
                LocalLogger.error("Falha ao reparar ${item.title}", e, TAG)
                failed++
            }
        }
        if (pendentes == 0) memoria.esquecer()
        return RepairSummary(
            repaired, failed, skipped, semArquivo, semResposta, naoEncontradas, pendentes,
            recusadasPeloMusicBrainz = recusadasPeloMusicBrainz,
        )
    }

    /**
     * Nome real do arquivo, sem extensao ("Blackout (MTV Unplugged)(M4A_128K)").
     * O URI exportado é um id de documento (`.../document/1234`), não o nome:
     * quem sabe é o ContentResolver.
     */
    private fun nomeDoArquivo(item: DownloadItemEntity): String? =
        listOfNotNull(item.exportedPath?.takeIf(String::isNotBlank), item.outputPath.takeIf(String::isNotBlank))
            .firstNotNullOfOrNull { arquivos.nomeAtual(it) }
            ?.substringBeforeLast('.')
            ?.ifBlank { null }

    private companion object {
        const val TAG = "MetadataRepairer"
    }
}

/** Variacoes do titulo para tentar depois que a busca normal falhou. */
private fun tentativasDeTitulo(titulo: String, artista: String): List<String> {
    val semBanda = titulo.takeIf {
        artista.isNotBlank() && it.length > artista.length + 1 && it.startsWith("$artista ", ignoreCase = true)
    }?.substring(artista.length + 1)?.trim()
    val semNumero = Regex("""^(.+?)\s+\d$""").matchEntire(semBanda ?: titulo)?.groupValues?.get(1)
    return listOfNotNull(semBanda, semNumero).distinct()
}

/** "Sem arquivo" (só SAF ou sumido do disco) não é falha: misturar os dois dava "626 falharam" sem causa. */
data class RepairSummary(
    val repaired: Int,
    val failed: Int,
    val skipped: Int,
    val semArquivo: Int,
    val semResposta: Int = 0,
    val naoEncontradas: Int = 0,
    val pendentes: Int = 0,
    val recusadasPeloMusicBrainz: Int = 0,
)
