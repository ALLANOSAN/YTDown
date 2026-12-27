package com.example.ytdown.core.media

import android.content.Context
import com.example.ytdown.core.artwork.AcaoDeCapa
import com.example.ytdown.core.artwork.ArtworkCacheManager
import com.example.ytdown.core.artwork.ArtworkPolicy
import com.example.ytdown.core.artwork.CamposQueFaltam
import com.example.ytdown.core.artwork.FanArtTvService
import com.example.ytdown.core.artwork.PythonMetadataBridge
import com.example.ytdown.core.business.LibrarySync
import com.example.ytdown.core.business.NomesDoArtista
import com.example.ytdown.core.domain.SongEntity
import com.example.ytdown.core.infrastructure.persistence.DownloadDao
import com.example.ytdown.core.metadata.MetadataExtractor
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.BuscadorDeGravacao
import com.example.ytdown.services.CoverArtArchiveService
import com.example.ytdown.services.LastfmService
import com.example.ytdown.services.MusicBrainzService
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MediaImportProcessor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val metadataExtractor: MetadataExtractor,
    private val musicBrainzService: MusicBrainzService,
    private val coverArtService: CoverArtArchiveService,
    private val fanArtTvService: FanArtTvService,
    private val artworkCacheManager: ArtworkCacheManager,
    private val pythonMetadataBridge: PythonMetadataBridge,
    private val downloadDao: DownloadDao,
    private val lastfmService: LastfmService,
    private val buscadorDeGravacao: BuscadorDeGravacao,
    private val tagsPeloDescritor: TagsPeloDescritor,
    private val nomesDoArtista: NomesDoArtista,
) {
    private val acessoAoSaf = AcessoAoSafDaImportacao(context)
    private val curadoria = CuradoriaDeMetadados(
        musicBrainzService = musicBrainzService,
        buscadorDeGravacao = buscadorDeGravacao,
        coverArtService = coverArtService,
        lastfmService = lastfmService,
        artworkCacheManager = artworkCacheManager,
        metadataExtractor = metadataExtractor,
        log = { mensagem -> log(mensagem) },
    )

    /**
     * Processa qualquer arquivo de audio adicionado ao app (Download ou Local).
     *
     * Fluxo: 0) pula se as tags ja estao completas (fora de download forcado);
     * 1) metadados basicos (parametros > tags do arquivo > filename); 2) MusicBrainz;
     * 3) capa (Cover Art Archive, depois iTunes/Deezer); 4) foto do artista (FanArt.tv);
     * 5) Mutagen grava as tags; 6) o item da biblioteca recebe o resultado.
     *
     * @param escolhido Lancamento escolhido pelo usuario na correcao de uma
     *   faixa: pula a busca no MusicBrainz e grava exatamente esse disco.
     * @param downloadId Item da biblioteca que recebe os metadados ao final (o
     *   caminho pode nao bater com o outputPath do download — ex: arquivo temp).
     */
    suspend fun process(
        audioPath: String,
        originalTitle: String? = null,
        knownArtist: String? = null,
        knownAlbum: String? = null,
        forceEnrichment: Boolean = false,
        downloadId: String? = null,
        escolhido: MusicBrainzRecording? = null,
    ) {
        withContext(Dispatchers.IO) {
            // SAF (content://) nao e regravavel por caminho: copia para temp, enriquece e devolve.
            // Sem isso o "Reparar Tags" desistia de toda biblioteca do seletor de pastas.
            if (audioPath.startsWith("content://")) {
                acessoAoSaf.processarViaSaf(audioPath) { caminho ->
                    process(caminho, originalTitle, knownArtist, knownAlbum, forceEnrichment, downloadId, escolhido)
                }
                return@withContext
            }

            val file = File(audioPath)
            if (!file.exists()) return@withContext

            val existingMeta = if (forceEnrichment) emptyMap() else pythonMetadataBridge.readExistingMetadata(audioPath)
            // Tag sentinela ("Unknown", "Desconhecido", "YTDown") nao conta como metadado:
            // senao arquivo marcado por build antigo pulava o enriquecimento pra sempre.
            val hasTitle = !MetadataUtils.isUnknownMetadata(existingMeta["title"])
            val hasArtist = !MetadataUtils.isUnknownMetadata(existingMeta["artist"])
            val hasAlbum = !MetadataUtils.isUnknownMetadata(existingMeta["album"])

            if (!forceEnrichment && pularSeJaLimpo(audioPath, existingMeta, downloadId)) return@withContext

            // cleanFilenameTitle em TODAS as origens, inclusive na tag existente: lixo de nome
            // de arquivo ("02 Nome(m4a 128k)") zera a busca no MusicBrainz. E idempotente.
            val filenameMeta = pythonMetadataBridge.extractMetadataFromFilename(originalTitle ?: file.name)
            var resolvedTitle = MetadataUtils.cleanFilenameTitle(
                originalTitle
                    ?: if (hasTitle) existingMeta["title"]!! else filenameMeta["title"] ?: file.nameWithoutExtension,
            )

            // "Unknown"/"Desconhecido" sao sentinelas: se vazarem, a query do MusicBrainz
            // zera e o guard de fallback rejeita o match correto.
            val resolvedArtist = MetadataUtils.sanitizeArtist(
                knownArtist ?: if (hasArtist) existingMeta["artist"]!! else filenameMeta["artist"],
            )

            if (resolvedArtist.isNotBlank()) {
                val stripped = MetadataUtils.stripArtistPrefix(resolvedTitle, resolvedArtist)
                if (stripped != resolvedTitle) {
                    log("Titulo continha prefixo do artista: \"$resolvedTitle\" -> \"$stripped\"")
                    resolvedTitle = stripped
                }
                // "Rez Band - The Main Event": o video usa outro nome da banda.
                if (" - " in resolvedTitle) {
                    val semOutroNome = MetadataUtils.tituloSemPrefixos(
                        resolvedTitle,
                        resolvedArtist,
                        null,
                        nomesDoArtista.outrosNomes(resolvedArtist),
                    )
                    if (semOutroNome != resolvedTitle) {
                        log("Titulo com outro nome do artista: \"$resolvedTitle\" -> \"$semOutroNome\"")
                        resolvedTitle = semOutroNome
                    }
                }
            }

            val resolvedAlbum = knownAlbum ?: if (hasAlbum) existingMeta["album"]!! else ""

            log("Buscando MusicBrainz para: ${resolvedArtist.ifBlank { "?" }} - $resolvedTitle")
            val mbResult = escolhido
                ?: resolvedTitle.takeIf { it.isNotBlank() }?.let { curadoria.buscarGravacao(audioPath, it, resolvedArtist) }

            val finalTitle = mbResult?.title ?: resolvedTitle.trim()
            val finalArtist = mbResult?.artist ?: resolvedArtist.trim()
            val finalAlbum = mbResult?.album ?: resolvedAlbum.trim()
            val duration = metadataExtractor.extract(audioPath).duration

            val albumArtPath = curadoria.capaDoCoverArt(mbResult, finalArtist, finalAlbum, finalTitle)
                ?: finalArtist.takeIf { it.isNotBlank() }
                    ?.let { curadoria.capaDoFallback(it, finalAlbum, finalTitle, originalTitle) }

            val artistArtPath = mbResult?.artistId?.let { artistId ->
                val artistCacheKey = artworkCacheManager.getArtistCacheKey(finalArtist)
                artworkCacheManager.getCachedArtistArt(artistCacheKey)?.absolutePath
                    ?: fanArtTvService.downloadArtistImage(artistId)
                        ?.let { artworkCacheManager.saveToArtistCache(artistCacheKey, it).absolutePath }
            }

            if (finalTitle.isNotBlank() || finalArtist.isNotBlank()) {
                // (null, null) so do faixaEDisco quando o lookup de /release falhou: a
                // gravacao existe e o que o arquivo ja tem e o unico numero confiavel.
                // O Discogs nao tem releaseId e numero, e deve apagar como antes.
                val manterNumeros = mbResult?.let {
                    it.releaseId != null && it.trackNumber == null && it.discNumber == null
                } == true
                val numeros = if (manterNumeros) {
                    val meta = pythonMetadataBridge.readExistingMetadata(audioPath)
                    meta["track_number"].orEmpty() to meta["disc_number"].orEmpty()
                } else "" to ""
                try {
                    log("Gravando metadados via Mutagen: $finalArtist - $finalTitle")
                    pythonMetadataBridge.writeFullMetadata(
                        path = audioPath,
                        title = finalTitle,
                        artist = finalArtist,
                        album = finalAlbum,
                        year = mbResult?.year,
                        albumArt = albumArtPath,
                        // "" apaga (Blackout de 1982: nao pode herdar a faixa de outro
                        // lancamento); numeros segura o do arquivo quando o lookup falhou.
                        trackNumber = numeros.first,
                        discNumber = numeros.second,
                    )
                } catch (e: Exception) {
                    LocalLogger.error("Erro ao gravar metadados: ${e.message}", e, TAG_IMPORTACAO)
                }
            }

            val entity = SongEntity(
                path = audioPath,
                title = finalTitle.ifBlank { MetadataUtils.cleanFilenameTitle(file.nameWithoutExtension) },
                artist = finalArtist.ifBlank { "" },
                album = finalAlbum.ifBlank { "" },
                duration = duration,
                albumArtwork = albumArtPath,
                artistArtwork = artistArtPath,
            )
            persistSong(entity, downloadId)
            log("Processamento concluido: ${finalArtist.ifBlank { "?" }} - $finalTitle | capa=${albumArtPath != null}")
        }
    }

    /**
     * PASSO 0: arquivo com tags limpas e capa so precisa completar o que falta. Devolve
     * true quando o enriquecimento pode ser pulado (o item da biblioteca ja foi gravado).
     */
    private suspend fun pularSeJaLimpo(
        audioPath: String,
        existingMeta: Map<String, String?>,
        downloadId: String?,
    ): Boolean {
        val hasArtwork = existingMeta["has_artwork"] == "true"
        // Mesmo criterio do Reparar Tags: titulo que ainda e nome de arquivo
        // ("02 Nome(m4a 128k)") nao e sentinela e passava como "ja tem metadados".
        val jaLimpo = !MetadataUtils.needsMetadataRepair(
            existingMeta["title"],
            existingMeta["artist"],
            existingMeta["album"],
            // a capa e checada logo abaixo, via cache
            hasArtwork = true,
        )
        if (!jaLimpo) return false

        // Tag limpa nao e reescrita: o artista do album vazio (escritor antigo) so se completa aqui.
        pythonMetadataBridge.completarArtistaDoAlbum(audioPath)
        val artist = existingMeta["artist"]!!
        val album = existingMeta["album"]!!
        val cacheKey = artworkCacheManager.chaveDaCapa(artist, album, existingMeta["title"].orEmpty())
        var cachedFile = artworkCacheManager.getCachedAlbumArt(cacheKey)

        if (hasArtwork && cachedFile == null) {
            val tempArtFile = File(context.cacheDir, "temp_art_${System.currentTimeMillis()}.jpg")
            if (pythonMetadataBridge.extractEmbeddedArtwork(audioPath, tempArtFile.absolutePath)) {
                cachedFile = artworkCacheManager.saveToAlbumCache(cacheKey, tempArtFile.readBytes())
                tempArtFile.delete()
            }
        }

        val acaoDeCapa = ArtworkPolicy.decidir(
            tagsLimpas = true,
            capaNoArquivo = hasArtwork,
            capaNoCache = cachedFile != null,
        )

        // Capa so no cache precisa entrar no arquivo: senao o player do app mostrava a capa
        // e qualquer outro player via a faixa sem APIC nenhuma.
        if (acaoDeCapa == AcaoDeCapa.EMBUTIR_DO_CACHE && cachedFile != null) {
            val embutiu = pythonMetadataBridge.embedAlbumArtwork(audioPath, cachedFile.absolutePath)
            log("Capa do cache embutida no arquivo: $embutiu — $audioPath")
            if (!embutiu) {
                LocalLogger.warning("Capa ficou so no cache, Mutagen recusou o arquivo: $audioPath", tag = TAG_IMPORTACAO)
            }
        }

        if (cachedFile == null || acaoDeCapa == AcaoDeCapa.ENRIQUECER) return false
        log("Arquivo com metadados e capa: ${existingMeta["title"]} — pulando enriquecimento")
        val entity = SongEntity(
            path = audioPath,
            title = existingMeta["title"]!!,
            artist = artist,
            album = album,
            duration = metadataExtractor.extract(audioPath).duration,
            albumArtwork = cachedFile.absolutePath,
            artistArtwork = artworkCacheManager.getCachedArtistArt(artworkCacheManager.getArtistCacheKey(artist))?.absolutePath,
        )
        persistSong(entity, downloadId)
        return true
    }

    /**
     * Preenche so o artista do album, sem MusicBrainz nem reescrever o resto.
     *
     * A biblioteca do aparelho e SAF: o `content://` vai para uma copia e so volta se o
     * arquivo mudou — sem isso o reparo regravaria a biblioteca inteira a cada rodada.
     */
    suspend fun completarArtistaDoAlbum(
        audioPath: String,
        campos: CamposQueFaltam = CamposQueFaltam(),
    ): Boolean = acessoAoSaf.completarArtistaDoAlbum(audioPath, campos, pythonMetadataBridge, tagsPeloDescritor)

    /** Duracao do audio em ms (arquivo ou content://), ou null se ilegivel. */
    suspend fun duracaoMs(audioPath: String): Long? = duracaoDoAudio(metadataExtractor, audioPath)

    /**
     * Propaga os metadados para o item da biblioteca — senao a lista segue mostrando
     * "Desconhecido". Sem downloadId nao ha item a atualizar.
     */
    private suspend fun persistSong(entity: SongEntity, downloadId: String?) {
        val download = downloadId?.let { downloadDao.getById(it) } ?: return
        downloadDao.upsert(LibrarySync.merge(download, entity))
        log("Sync biblioteca: ${entity.artist} - ${entity.title} | capa=${entity.albumArtwork != null}")
    }

    private fun log(mensagem: String) {
        android.util.Log.d(TAG_IMPORTACAO, mensagem)
    }

    companion object {
        /**
         * Extensao da copia temporaria de um `content://`: pelo tipo MIME; sem ele, pelo nome
         * do documento. So os formatos que o metadata.py grava — fora disso, nulo.
         */
        fun extensaoDoAudio(mimeType: String?, safUri: String): String? =
            AcessoAoSafDaImportacao.extensaoDoAudio(mimeType, safUri)
    }
}
