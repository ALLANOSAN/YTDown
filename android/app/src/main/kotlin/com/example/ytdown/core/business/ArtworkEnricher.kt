package com.example.ytdown.core.business

import com.example.ytdown.core.artwork.AcaoDeReparo
import com.example.ytdown.core.artwork.ArtworkCacheManager
import com.example.ytdown.core.artwork.ReparoDeCapaPolicy
import com.example.ytdown.services.BuscaDeGravacao
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Botão "Capas" — reconsulta o MusicBrainz item a item, baixa a capa do álbum
 * de origem e grava no arquivo (Mutagen) + cache. A foto do artista vai só para
 * o cache, nunca para o arquivo.
 *
 * Depende de portas, não dos serviços concretos: o antigo acoplamento com o
 * PythonMetadataBridge (Chaquopy) tornava a varredura inteira inverificável.
 */
@Singleton
class ArtworkEnricher @Inject constructor(
    private val biblioteca: BibliotecaDeAudio,
    private val lookup: RecordingLookup,
    private val capas: CoverSource,
    private val escritor: TagWriter,
    private val cache: ArtworkCacheManager,
) {

    suspend fun enrichAll(onProgress: (Float, String) -> Unit): ArtworkSummary {
        val items = biblioteca.itens()
        var atualizados = 0
        var falhas = 0
        var pulados = 0
        var semCapa = 0
        var semResposta = 0
        var pendentes = 0
        var processados = 0
        val disjuntor = DisjuntorDoMusicBrainz()

        for (item in items) {
            processados++
            onProgress(processados / items.size.toFloat(), "Capas: ${item.title}")

            // Antes de qualquer rede: arquivo que sumiu do disco nao pode
            // gastar requisicao de uma API limitada a 1 por segundo.
            val targetPath = when (
                val alvo = com.example.ytdown.core.business.RepairTarget.resolver(item.outputPath, item.exportedPath) {
                    // isFile: download exportado guarda a PASTA em outputPath.
                    it.startsWith("content://") || File(it).isFile
                }
            ) {
                is com.example.ytdown.core.business.RepairTarget.Arquivo -> alvo.path
                com.example.ytdown.core.business.RepairTarget.Saf -> {
                    // Fallback para a cache local se o exportado for SAF, pois
                    // a escrita (Mutagen/Python) ainda nao suporta content://
                    item.outputPath.takeIf { !it.startsWith("content://") && File(it).isFile }
                        ?: item.exportedPath
                }
                com.example.ytdown.core.business.RepairTarget.SemArquivo -> null
            }

            if (targetPath == null || (targetPath.startsWith("content://") == false && !File(targetPath).isFile)) {
                falhas++
                continue
            }

            try {
                val knownArtist = MetadataUtils.sanitizeArtist(item.artist)
                val primeira = lookup.consultar(item.title.trim(), knownArtist)
                disjuntor.registrar(primeira)
                var mbResult = (primeira as? BuscaDeGravacao.Encontrada)?.gravacao
                var semFonte = primeira is BuscaDeGravacao.SemResposta

                // O artista gravado no arquivo costuma divergir do MusicBrainz.
                // A busca so por titulo recupera o caso, mas o resultado so vale
                // se o artista bater — homonimo de outra banda traria a capa do
                // disco errado. Comparacao normalizada: apostrofo tipografico e
                // caixa rejeitariam o match certo.
                if (primeira is BuscaDeGravacao.NaoEncontrada && knownArtist.isNotBlank()) {
                    val porTitulo = lookup.consultar(item.title.trim(), "")
                    disjuntor.registrar(porTitulo)
                    when (porTitulo) {
                        is BuscaDeGravacao.Encontrada -> if (
                            MetadataUtils.normalizeForMatch(knownArtist) ==
                            MetadataUtils.normalizeForMatch(porTitulo.gravacao.artist)
                        ) {
                            mbResult = porTitulo.gravacao
                        }
                        BuscaDeGravacao.SemResposta -> semFonte = true
                        BuscaDeGravacao.NaoEncontrada -> Unit
                    }
                }

                // Servidor fora: seguir faixa por faixa gastaria ~15 s cada sem
                // conferir nada. Para e diz quantas ficaram para depois.
                if (semFonte) {
                    semResposta++
                    if (disjuntor.aberto) {
                        pendentes = items.size - processados
                        LocalLogger.warning(
                            "MusicBrainz fora do ar — capas pausadas, $pendentes pendentes",
                            tag = "ArtworkEnricher"
                        )
                        break
                    }
                    continue
                }

                // Sem resposta do MusicBrainz nao da para decidir nada sobre a capa.
                // Seguir em frente montava a chave de cache com o album ANTIGO — o
                // da coletanea — acertava a entrada envenenada e regravava a capa
                // errada no arquivo, contando como sucesso.
                if (ReparoDeCapaPolicy.decidir(
                        albumAtual = item.album,
                        albumDoMusicBrainz = mbResult?.album,
                        temCapa = item.albumArtPath != null,
                    ) == AcaoDeReparo.SEM_FONTE
                ) {
                    LocalLogger.debug(
                        "MusicBrainz sem resposta para ${item.title} — capa preservada",
                        tag = "ArtworkEnricher"
                    )
                    pulados++
                    continue
                }

                // MusicBrainz e a fonte de verdade; o banco so entra quando ele falha.
                // Usar o album do banco aqui manteria a chave do cache apontando
                // para a capa da coletanea.
                val artist = MetadataUtils.sanitizeArtist(mbResult?.artist)
                    .ifBlank { knownArtist }
                val album = mbResult?.album?.trim()?.ifBlank { null }
                    ?: item.album?.trim().orEmpty()

                val chave = cache.chaveDaCapa(artist, album, item.title.trim())
                val albumArtPath = cache.getCachedAlbumArt(chave)?.absolutePath
                    ?: (
                        capas.capaDoRelease(mbResult?.releaseGroupId, mbResult?.releaseId)
                            // O CAA nao cobre boa parte do catalogo; sem este
                            // fallback esses discos ficariam sem capa nenhuma.
                            ?: capas.capaAlternativa(artist, album, item.title.trim())
                        )?.let { cache.saveToAlbumCache(chave, it).absolutePath }

                // Nenhuma fonte devolveu capa: nao ha o que gravar nem o que
                // atualizar. Contar isso como sucesso inflava o numero da tela de
                // ajustes e escondia que a varredura nao achou nada.
                if (albumArtPath == null) {
                    semCapa++
                    continue
                }

                // Arte de artista, nao capa: vai para o cache e para o banco, nunca
                // para o APIC do arquivo — embutida la substituiria a capa do disco.
                val artistArtPath = mbResult?.artistId?.let { artistId ->
                    val chaveArtista = cache.getArtistCacheKey(artist)
                    cache.getCachedArtistArt(chaveArtista)?.absolutePath
                        ?: capas.fotoDoArtista(artistId)
                            ?.let { cache.saveToArtistCache(chaveArtista, it).absolutePath }
                }

                val finalTitle = mbResult?.title?.trim()?.ifBlank { null } ?: item.title.trim()

                val gravou = escritor.gravar(
                    path = targetPath,
                    title = finalTitle,
                    artist = artist,
                    album = album,
                    year = mbResult?.year,
                    albumArt = albumArtPath,
                    trackNumber = mbResult?.trackNumber,
                    discNumber = mbResult?.discNumber,
                )
                // Mutagen recusou (content:// sem copia interna, arquivo
                // corrompido): atualizar o banco mostraria tags que o arquivo
                // nao tem e contaria sucesso.
                if (!gravou) {
                    LocalLogger.warning(
                        "Mutagen recusou ${item.title} — biblioteca preservada",
                        tag = "ArtworkEnricher"
                    )
                    falhas++
                    continue
                }

                // O que foi gravado no arquivo e o que a biblioteca mostra nao
                // podem divergir.
                biblioteca.atualizar(
                    item.copy(
                        title = if (albumArtPath != null) finalTitle else item.title,
                        artist = artist,
                        album = album.ifBlank { item.album.orEmpty() },
                        albumArtPath = albumArtPath ?: item.albumArtPath,
                        artistArtPath = artistArtPath ?: item.artistArtPath,
                    )
                )
                atualizados++
            } catch (e: Exception) {
                // Um item problematico nao pode abortar a varredura:
                // sem isto a primeira faixa ruim impedia o processamento
                // de todas as seguintes.
                LocalLogger.error(
                    "Erro nas capas de ${item.title}: ${e.message}", e, "ArtworkEnricher"
                )
                falhas++
            }
        }
        return ArtworkSummary(atualizados, falhas, pulados, semResposta, pendentes, semCapa)
    }
}

/** Desfechos da varredura de capas. A ordem alimenta o destructuring no ViewModel. */
data class ArtworkSummary(
    val atualizados: Int,
    val falhas: Int,
    val pulados: Int,
    val semResposta: Int = 0,
    val pendentes: Int = 0,
    val semCapa: Int = 0,
)
