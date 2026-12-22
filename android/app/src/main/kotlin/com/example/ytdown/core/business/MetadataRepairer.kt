package com.example.ytdown.core.business

import com.example.ytdown.core.artwork.AcaoDeReparo
import com.example.ytdown.services.BuscaDeGravacao
import com.example.ytdown.utils.MetadataUtils
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import com.example.ytdown.utils.LocalLogger

/**
 * Botão "Reparar Tags" — reenriquece a biblioteca inteira.
 *
 * Delega ao MediaImportProcessor, que é o pipeline completo:
 *   MusicBrainz (título, artista, álbum, ano, faixa, disco)
 *   → Cover Art Archive / Last.fm (capa) → FanArt.tv (foto do artista)
 *   → Mutagen (grava tudo no arquivo) → banco.
 *
 * A implementação anterior usava enrich.py, que só devolve título/artista/álbum
 * — sem número de faixa, sem ano e sem os IDs necessários pra buscar a capa.
 */
@Singleton
class MetadataRepairer @Inject constructor(
    private val biblioteca: BibliotecaDeAudio,
    private val lookup: RecordingLookup,
    private val enriquecedor: EnriquecedorDeItem,
    private val nomes: NomesDoArtista? = null,
    /**
     * Faixas ja conferidas numa rodada que pausou. O MusicBrainz caiu duas
     * vezes perto da faixa 458 de 722 e cada novo toque recomecava do zero.
     * Esquecida quando uma rodada chega ao fim sem pausa.
     */
    private val memoria: MemoriaDoReparo = MemoriaDoReparoEmMemoria(),
    private val conectividade: Conectividade = SempreConectado,
) {

    suspend fun repairAll(
        onProgress: (Float, String) -> Unit
    ): RepairSummary {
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
        var processed = 0
        val disjuntor = DisjuntorDoMusicBrainz()
        val conferidos = memoria.conferidos()

        for (item in items) {
            processed++
            onProgress(processed / items.size.toFloat(), "Processando: ${item.title}")
            if (item.id in conferidos) {
                skipped++
                continue
            }
            // Sem internet no celular: pausa ja. Esperar o disjuntor gastava
            // ~17 s de tempo-limite por faixa, tres faixas, para nada.
            if (!conectividade.temInternet()) {
                pendentes = items.size - processed + 1
                LocalLogger.warning("Sem internet — reparo pausado, $pendentes pendentes", tag = "MetadataRepairer")
                break
            }

            // SAF agora e suportado: o MediaImportProcessor copia para temp,
            // enriquece e devolve. Sem isso, biblioteca adicionada pelo seletor
            // de pastas do Android era 100% recusada ("626 falharam").
            val targetPath = when (
                val alvo = RepairTarget.resolver(item.outputPath, item.exportedPath) {
                    // isFile: download exportado guarda a PASTA em outputPath.
                    it.startsWith("content://") || File(it).isFile
                }
            ) {
                is RepairTarget.Arquivo -> alvo.path
                RepairTarget.Saf -> item.exportedPath?.takeIf { it.startsWith("content://") }
                    ?: item.outputPath
                RepairTarget.SemArquivo -> {
                    LocalLogger.debug(
                        "Arquivo inexistente: ${item.title} (out=${item.outputPath}, " +
                            "exp=${item.exportedPath})",
                        tag = "MetadataRepairer"
                    )
                    semArquivo++
                    continue
                }
            }

            // Olhar so as strings nao basta: "Heavy Righteous Metal" e limpo e
            // e coletanea. So comparando com o album que o MusicBrainz devolve
            // da para saber que a faixa esta gravada com o disco errado — era
            // por isso que este botao pulava justamente esses itens.
            var titulo = MetadataUtils.tituloSemPrefixos(
                MetadataUtils.cleanFilenameTitle(item.title), item.artist, item.album
            )
            // "Rez Band - The Main Event": prefixo com outro nome da banda. So
            // consulta (Discogs, guardado por artista) quando ainda sobra " - ".
            if (nomes != null && " - " in titulo && !item.artist.isNullOrBlank()) {
                titulo = MetadataUtils.tituloSemPrefixos(
                    titulo, item.artist, item.album, nomes.outrosNomes(item.artist!!)
                )
            }
            var artista = MetadataUtils.sanitizeArtist(item.artist)
            // Duracao e marca de ao vivo separam versoes de mesmo titulo. O
            // titulo salvo perdeu o "(MTV Unplugged)" em 19 faixas, mas o nome
            // do arquivo ainda tem: sem ele, todas iam para o disco de estudio.
            val duracao = runCatching { enriquecedor.duracaoMs(targetPath) }.getOrNull()
            val marca = MetadataUtils.marcaDeAoVivo(item.title)
                ?: MetadataUtils.marcaDeAoVivo(nomeDoArquivo(item))
            val tituloDaBusca = if (marca != null && MetadataUtils.marcaDeAoVivo(titulo) == null) {
                "$titulo ($marca)"
            } else titulo
            val primeira = lookup.consultar(tituloDaBusca, artista, duracao)
            disjuntor.registrar(primeira)
            var mbResult = (primeira as? BuscaDeGravacao.Encontrada)?.gravacao
            var veioPorRecusa = (primeira as? BuscaDeGravacao.Encontrada)?.recusadoPeloMusicBrainz == true
            var semFonte = primeira is BuscaDeGravacao.SemResposta

            // Artista errado nao se corrige buscando com ele: o canal "David
            // Carvalho" gravado em faixas do Fruto Sagrado voltava vazio e o
            // item ficava errado para sempre. O titulo "Fruto Sagrado - ..."
            // ainda dizia quem era o artista.
            var artistaCorrigido = false
            if (primeira is BuscaDeGravacao.NaoEncontrada) {
                val doTitulo = MetadataUtils.guessArtistFromTitle(titulo)
                if (doTitulo != null &&
                    MetadataUtils.normalizeForMatch(doTitulo) != MetadataUtils.normalizeForMatch(artista)
                ) {
                    val semPrefixo = MetadataUtils.stripArtistPrefix(titulo, doTitulo)
                    val segunda = lookup.consultar(semPrefixo, doTitulo, duracao)
                    disjuntor.registrar(segunda)
                    when (segunda) {
                        is BuscaDeGravacao.Encontrada -> {
                            mbResult = segunda.gravacao
                            veioPorRecusa = segunda.recusadoPeloMusicBrainz
                            titulo = semPrefixo
                            artista = doTitulo
                            artistaCorrigido = true
                        }
                        BuscaDeGravacao.SemResposta -> semFonte = true
                        BuscaDeGravacao.NaoEncontrada -> Unit
                    }
                }
            }

            // Lixo de nome de arquivo que so da para tirar tentando: "Petra
            // Thorns" (banda grudada sem hifen) e "All for One 1" (numero
            // sobrando). So como nova tentativa e so se achar — "Queen of
            // Hearts" e "Song 2" existem assim e a primeira busca ja os acha.
            if (mbResult == null && !semFonte) {
                for (tentativa in tentativasDeTitulo(titulo, artista)) {
                    val outra = lookup.consultar(tentativa, artista, duracao)
                    disjuntor.registrar(outra)
                    when (outra) {
                        is BuscaDeGravacao.Encontrada -> {
                            mbResult = outra.gravacao
                            veioPorRecusa = outra.recusadoPeloMusicBrainz
                            titulo = tentativa
                        }
                        BuscaDeGravacao.SemResposta -> semFonte = true
                        BuscaDeGravacao.NaoEncontrada -> Unit
                    }
                    if (mbResult != null || semFonte) break
                }
            }

            if (semFonte) {
                // Silencio nao e "ja estava completo": contar como pulado fazia a
                // tela dizer "Nada a fazer" quando o MusicBrainz estava fora.
                LocalLogger.debug("Sem resposta do MusicBrainz: ${item.title}", tag = "MetadataRepairer")
                semResposta++
                // Servidor fora: cada faixa seguinte gastaria ~15 s de
                // retentativa sem conferir nada. Para e diz quantas ficaram.
                if (disjuntor.aberto) {
                    pendentes = items.size - processed
                    LocalLogger.warning(
                        "MusicBrainz fora do ar — reparo pausado, $pendentes pendentes",
                        tag = "MetadataRepairer"
                    )
                    break
                }
                continue
            }

            if (veioPorRecusa) recusadasPeloMusicBrainz++

            // Titulo que ainda carrega nome de arquivo e reescrito mesmo com o
            // album certo — senao "Leviticus - I'm A Believer" ficava para sempre.
            val tituloLimpou = mbResult != null && titulo != item.title.trim()
            val acao = if (artistaCorrigido || tituloLimpou) AcaoDeReparo.REESCREVER else ReparoDeTagsPolicy.decidir(
                title = item.title,
                artist = item.artist,
                album = item.album,
                temCapa = item.albumArtPath != null,
                albumDoMusicBrainz = mbResult?.album,
            )
            if (acao == AcaoDeReparo.SEM_FONTE) {
                // O MusicBrainz respondeu e nao conhece a faixa: nada a comparar.
                LocalLogger.debug("Nao encontrada no MusicBrainz: ${item.title}", tag = "MetadataRepairer")
                naoEncontradas++
                memoria.marcar(item.id)
                continue
            }
            if (acao == AcaoDeReparo.NADA) {
                LocalLogger.debug(
                    "Pulando ${item.title} — $acao", tag = "MetadataRepairer"
                )
                // Album certo nao quer dizer tag completa: 275 faixas estavam
                // sem artista do album e o reparo, pulando-as, nunca o gravava.
                // Idem ano e faixa: "Let Me Fight" ficava sem os dois enquanto
                // "He's My Life", do mesmo disco, era reescrita e ganhava.
                try {
                    enriquecedor.completarArtistaDoAlbum(targetPath, mbResult)
                } catch (e: Exception) {
                    LocalLogger.error("Falha ao completar artista do album: ${item.title}", e, "MetadataRepairer")
                }
                skipped++
                memoria.marcar(item.id)
                continue
            }

            try {
                val albumConhecido = item.album?.trim()?.takeUnless { MetadataUtils.isUnknownMetadata(it) }
                val decidida = mbResult
                if (decidida != null) {
                    // Grava o que se decidiu. Pesquisar de novo no processador
                    // trazia outro album para faixa com centenas de gravacoes:
                    // "Still Loving You" decidida com Love at First Sting e
                    // gravada com Comeblack. E evita a segunda consulta.
                    enriquecedor.enriquecerCom(
                        audioPath = targetPath,
                        gravacao = decidida,
                        title = titulo,
                        artist = artista.takeIf { it.isNotBlank() },
                        album = albumConhecido,
                        downloadId = item.id,
                    )
                } else {
                    enriquecedor.enriquecer(
                        audioPath = targetPath,
                        title = titulo,
                        artist = artista.takeIf { it.isNotBlank() },
                        album = albumConhecido,
                        downloadId = item.id,
                    )
                }
                repaired++
                memoria.marcar(item.id)
            } catch (e: Exception) {
                LocalLogger.error("Falha ao reparar ${item.title}", e, "MetadataRepairer")
                failed++
            }
        }
        if (pendentes == 0) memoria.esquecer()
        return RepairSummary(
            repaired, failed, skipped, semArquivo, semResposta, naoEncontradas, pendentes,
            recusadasPeloMusicBrainz = recusadasPeloMusicBrainz,
        )
    }
}

/** Nome do arquivo da faixa, sem extensao ("Blackout (MTV Unplugged)(M4A_128K)"). */
internal fun nomeDoArquivo(item: com.example.ytdown.core.domain.DownloadItemEntity): String? {
    val caminho = item.exportedPath?.takeIf { it.isNotBlank() } ?: item.outputPath
    if (caminho.isBlank()) return null
    val decodificado = runCatching { java.net.URLDecoder.decode(caminho.replace("+", "%2B"), "UTF-8") }
        .getOrDefault(caminho)
    return decodificado.substringAfterLast('/').substringBeforeLast('.').ifBlank { null }
}

/** Variacoes do titulo para tentar depois que a busca normal falhou. */
private fun tentativasDeTitulo(titulo: String, artista: String): List<String> {
    val semBanda = titulo.takeIf {
        artista.isNotBlank() && it.length > artista.length + 1 && it.startsWith("$artista ", ignoreCase = true)
    }?.substring(artista.length + 1)?.trim()
    val base = semBanda ?: titulo
    val semNumero = Regex("""^(.+?)\s+\d$""").matchEntire(base)?.groupValues?.get(1)
    return listOfNotNull(semBanda, semNumero).distinct()
}

/**
 * Quatro desfechos distintos, não três: "sem arquivo" (só SAF ou sumido do
 * disco) não é falha, e misturar os dois produzia "626 falharam" sem causa.
 */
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
