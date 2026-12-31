package com.example.ytdown.core.business

import com.example.ytdown.core.artwork.*
import com.example.ytdown.core.domain.ArtistName
import com.example.ytdown.core.domain.AlbumName
import com.example.ytdown.core.domain.FilePath
import com.example.ytdown.core.domain.MediaMetadata
import com.example.ytdown.core.domain.MediaTitle
import com.example.ytdown.services.BuscaDeGravacao
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Botão "Capas": reconsulta o MusicBrainz item a item, baixa a capa do álbum de origem e grava no
 * arquivo (Mutagen) + cache. A foto do artista vai só para o cache, nunca para o arquivo.
 */
@Singleton
class ArtworkEnricher @Inject constructor(
    private val biblioteca: BibliotecaDeAudio,
    private val lookup: RecordingLookup,
    private val capas: CoverSource,
    private val escritor: TagWriter,
    private val reescritor: TagRewriter,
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
        val disjuntor = DisjuntorDoMusicBrainz()

        for ((indice, item) in items.withIndex()) {
            onProgress((indice + 1) / items.size.toFloat(), "Capas: ${item.title}")

            // Antes de qualquer rede: arquivo sumido não gasta requisição de uma API de 1 por segundo.
            // Apenas content:// não é falha: quem só tem export SAF é alvo válido (ver abaixo).
            val targetPath = RepairTarget.caminhoParaEnriquecer(item)
            if (targetPath == null) {
                falhas++
                continue
            }

            try {
                val titulo = item.title.trim()
                val knownArtist = MetadataUtils.sanitizeArtist(item.artist)
                val primeira = lookup.consultar(titulo, knownArtist)
                disjuntor.registrar(primeira)
                var mbResult = (primeira as? BuscaDeGravacao.Encontrada)?.gravacao
                var semFonte = primeira is BuscaDeGravacao.SemResposta ||
                    primeira is BuscaDeGravacao.RecusadaSemAchado

                // O artista do arquivo costuma divergir do MusicBrainz: a busca só por título recupera,
                // mas só vale se o artista bater (normalizado) — homônimo traria a capa de outro disco.
                if (primeira is BuscaDeGravacao.NaoEncontrada && knownArtist.isNotBlank()) {
                    val porTitulo = lookup.consultar(titulo, "")
                    disjuntor.registrar(porTitulo)
                    when (porTitulo) {
                        is BuscaDeGravacao.Encontrada -> if (
                            MetadataUtils.normalizeForMatch(knownArtist) ==
                            MetadataUtils.normalizeForMatch(porTitulo.gravacao.artist)
                        ) {
                            mbResult = porTitulo.gravacao
                        }
                        BuscaDeGravacao.SemResposta, BuscaDeGravacao.RecusadaSemAchado -> semFonte = true
                        BuscaDeGravacao.NaoEncontrada -> Unit
                    }
                }

                // Servidor fora: seguir faixa por faixa gastaria ~15 s cada sem conferir nada.
                if (semFonte) {
                    // Faixa sem capa nenhuma: a busca alternativa (Last.fm) nao depende do MusicBrainz.
                    // Grava so a capa no arquivo: artista e album nulos nao mexem nas outras tags.
                    if (item.albumArtPath == null) {
                        val album = item.album?.trim().orEmpty()
                        val chave = cache.chaveDaCapa(knownArtist, album, titulo)
                        val caminho = cache.getCachedAlbumArt(chave)?.absolutePath
                            ?: capas.capaAlternativa(knownArtist, album, titulo)
                                ?.let { cache.saveToAlbumCache(chave, it).absolutePath }
                        if (caminho != null) {
                            val gravouCapa = reescritor.reescrever(
                                path = FilePath(targetPath),
                                metadata = MediaMetadata(MediaTitle(titulo), null, null),
                                exportedPath = targetPath.takeIf { it.startsWith("content://") },
                                artworkUrl = caminho,
                            ).isSuccess()
                            if (gravouCapa) {
                                biblioteca.atualizar(item.copy(albumArtPath = caminho))
                                atualizados++
                            } else {
                                falhas++
                            }
                            continue
                        }
                    }
                    semResposta++
                    if (disjuntor.aberto) {
                        pendentes = items.size - indice - 1
                        LocalLogger.warning("MusicBrainz fora do ar — capas pausadas, $pendentes pendentes", tag = TAG)
                        break
                    }
                    continue
                }

                // Sem resposta não dá para decidir: seguir montava a chave do cache com o álbum ANTIGO
                // (da coletânea) e regravava a capa errada, contando como sucesso.
                val acao = ReparoDeCapaPolicy.decidir(item.album, mbResult?.album, item.albumArtPath != null)
                if (acao == AcaoDeReparo.SEM_FONTE) {
                    LocalLogger.debug("MusicBrainz sem resposta para ${item.title} — capa preservada", tag = TAG)
                    pulados++
                    continue
                }

                // O MusicBrainz é a fonte de verdade; o álbum do banco manteria a chave da coletânea.
                val artist = MetadataUtils.sanitizeArtist(mbResult?.artist).ifBlank { knownArtist }
                val album = mbResult?.album?.trim()?.ifBlank { null } ?: item.album?.trim().orEmpty()
                val chave = cache.chaveDaCapa(artist, album, titulo)
                val albumArtPath = cache.getCachedAlbumArt(chave)?.absolutePath
                    ?: (
                        capas.capaDoRelease(mbResult?.releaseGroupId, mbResult?.releaseId)
                            // O CAA não cobre boa parte do catálogo: sem isto esses discos ficam sem capa.
                            ?: capas.capaAlternativa(artist, album, titulo)
                        )?.let { cache.saveToAlbumCache(chave, it).absolutePath }
                // Nenhuma fonte devolveu capa: contar como sucesso escondia que nada foi achado.
                if (albumArtPath == null) {
                    semCapa++
                    continue
                }

                // Foto do artista vai para cache e banco, nunca para o APIC: lá substituiria a capa.
                val artistArtPath = mbResult?.artistId?.let { artistId ->
                    val chaveArtista = cache.getArtistCacheKey(artist)
                    cache.getCachedArtistArt(chaveArtista)?.absolutePath
                        ?: capas.fotoDoArtista(artistId)?.let { cache.saveToArtistCache(chaveArtista, it).absolutePath }
                }
                val finalTitle = mbResult?.title?.trim()?.ifBlank { null } ?: titulo
                val gravou = if (targetPath.startsWith("content://")) {
                    // Mutagen não abre content://: copia para o cache, regrava e devolve na URI
                    // (mesmo caminho do editarFaixa). year/faixa/disco ficam como estão.
                    reescritor.reescrever(
                        path = FilePath(targetPath),
                        metadata = MediaMetadata(
                            MediaTitle(finalTitle),
                            ArtistName(artist),
                            AlbumName(album),
                        ),
                        exportedPath = targetPath,
                        artworkUrl = albumArtPath,
                    ).isSuccess()
                } else {
                    escritor.gravar(
                        path = targetPath,
                        title = finalTitle,
                        artist = artist,
                        album = album,
                        year = mbResult?.year,
                        albumArt = albumArtPath,
                        trackNumber = mbResult?.trackNumber,
                        discNumber = mbResult?.discNumber,
                    )
                }
                // Mutagen recusou: atualizar o banco mostraria tags que o arquivo não tem.
                if (!gravou) {
                    LocalLogger.warning("Mutagen recusou ${item.title} — biblioteca preservada", tag = TAG)
                    falhas++
                    continue
                }
                // O que foi gravado no arquivo e o que a biblioteca mostra não podem divergir.
                biblioteca.atualizar(
                    item.copy(
                        title = finalTitle,
                        artist = artist,
                        album = album.ifBlank { item.album.orEmpty() },
                        albumArtPath = albumArtPath,
                        artistArtPath = artistArtPath ?: item.artistArtPath,
                    ),
                )
                atualizados++
            } catch (e: Exception) {
                // Um item ruim não pode abortar a varredura inteira.
                LocalLogger.error("Erro nas capas de ${item.title}: ${e.message}", e, TAG)
                falhas++
            }
        }
        return ArtworkSummary(atualizados, falhas, pulados, semResposta, pendentes, semCapa)
    }

    private companion object {
        const val TAG = "ArtworkEnricher"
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
