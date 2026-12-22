package com.example.ytdown.core.media

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

import com.example.ytdown.core.business.LibrarySync
import com.example.ytdown.core.domain.SongEntity
import com.example.ytdown.core.infrastructure.persistence.DownloadDao
import com.example.ytdown.core.metadata.MetadataExtractor
import com.example.ytdown.core.artwork.AcaoDeCapa
import com.example.ytdown.core.artwork.ArtworkPolicy
import com.example.ytdown.core.artwork.FanArtTvService
import com.example.ytdown.core.artwork.ArtworkCacheManager
import com.example.ytdown.core.artwork.PythonMetadataBridge
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.*
import com.example.ytdown.services.LastfmService
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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
    private val tagsPeloDescritor: com.example.ytdown.core.media.TagsPeloDescritor,
    private val nomesDoArtista: com.example.ytdown.core.business.NomesDoArtista,
) {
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
                processarViaSaf(audioPath, originalTitle, knownArtist, knownAlbum, forceEnrichment, downloadId, escolhido)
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
                    ?: if (hasTitle) existingMeta["title"]!! else filenameMeta["title"] ?: file.nameWithoutExtension
            )

            // "Unknown"/"Desconhecido" sao sentinelas: se vazarem, a query do MusicBrainz
            // zera e o guard de fallback rejeita o match correto.
            val resolvedArtist = MetadataUtils.sanitizeArtist(
                knownArtist ?: if (hasArtist) existingMeta["artist"]!! else filenameMeta["artist"]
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
                        resolvedTitle, resolvedArtist, null, nomesDoArtista.outrosNomes(resolvedArtist)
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
                ?: resolvedTitle.takeIf { it.isNotBlank() }?.let { buscarGravacao(audioPath, it, resolvedArtist) }

            val finalTitle = mbResult?.title ?: resolvedTitle.trim()
            val finalArtist = mbResult?.artist ?: resolvedArtist.trim()
            val finalAlbum = mbResult?.album ?: resolvedAlbum.trim()
            val duration = metadataExtractor.extract(audioPath).duration

            val albumArtPath = capaDoCoverArt(mbResult, finalArtist, finalAlbum, finalTitle)
                ?: finalArtist.takeIf { it.isNotBlank() }
                    ?.let { capaDoFallback(it, finalAlbum, finalTitle, originalTitle) }

            val artistArtPath = mbResult?.artistId?.let { artistId ->
                val artistCacheKey = artworkCacheManager.getArtistCacheKey(finalArtist)
                artworkCacheManager.getCachedArtistArt(artistCacheKey)?.absolutePath
                    ?: fanArtTvService.downloadArtistImage(artistId)
                        ?.let { artworkCacheManager.saveToArtistCache(artistCacheKey, it).absolutePath }
            }

            if (finalTitle.isNotBlank() || finalArtist.isNotBlank()) {
                try {
                    log("Gravando metadados via Mutagen: $finalArtist - $finalTitle")
                    pythonMetadataBridge.writeFullMetadata(
                        path = audioPath,
                        title = finalTitle,
                        artist = finalArtist,
                        album = finalAlbum,
                        year = mbResult?.year,
                        albumArt = albumArtPath,
                        // Com gravacao decidida, numero desconhecido e "" (apaga), nao null (mantem):
                        // a Blackout de 1982 ficou com a faixa 5 do Comeblack, de uma gravacao anterior.
                        trackNumber = mbResult?.let { it.trackNumber ?: "" },
                        discNumber = mbResult?.let { it.discNumber ?: "" }
                    )
                } catch (e: Exception) {
                    LocalLogger.error("Erro ao gravar metadados: ${e.message}", e, TAG)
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
                addedAt = System.currentTimeMillis()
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
            existingMeta["title"], existingMeta["artist"], existingMeta["album"],
            hasArtwork = true // a capa e checada logo abaixo, via cache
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
                LocalLogger.warning("Capa ficou so no cache, Mutagen recusou o arquivo: $audioPath", tag = TAG)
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
            addedAt = System.currentTimeMillis()
        )
        persistSong(entity, downloadId)
        return true
    }

    /** MusicBrainz (ou Discogs, se ele nao tiver a faixa), com a duracao para separar original, regravacao e ao vivo. */
    private suspend fun buscarGravacao(audioPath: String, title: String, artist: String): MusicBrainzRecording? {
        val achado = (buscadorDeGravacao.consultar(title, artist, duracaoMs(audioPath)) as? BuscaDeGravacao.Encontrada)
            ?.gravacao
        log("MusicBrainz busca com artista: ${achado != null} -> título=\"${achado?.title}\" artista=\"${achado?.artist}\"")
        if (achado != null || artist.isBlank()) return achado

        log("MusicBrainz sem resultados c/ artista. Tentando só com título: \"$title\"")
        val fallback = musicBrainzService.searchRecording(title, "") ?: return null
        // So aceita se o artista bater. Normalizado: o MusicBrainz mistura apostrofo U+2019
        // com ASCII e alterna caixa no catalogo da mesma banda.
        if (MetadataUtils.normalizeForMatch(artist) == MetadataUtils.normalizeForMatch(fallback.artist)) {
            log("MusicBrainz fallback aceito: \"${fallback.title}\" artista=\"${fallback.artist}\"")
            return fallback
        }
        log("MusicBrainz fallback REJEITADO: artista diverge (esperado=\"$artist\", obtido=\"${fallback.artist}\")")
        return null
    }

    /** PASSO 3: capa do Cover Art Archive pelos IDs do MusicBrainz. */
    private suspend fun capaDoCoverArt(mb: MusicBrainzRecording?, artist: String, album: String, title: String): String? {
        if (mb == null || (mb.releaseGroupId == null && mb.releaseId == null)) return null
        val albumCacheKey = artworkCacheManager.chaveDaCapa(artist, album, title)
        artworkCacheManager.getCachedAlbumArt(albumCacheKey)?.let { return it.absolutePath }
        val bytes = when {
            mb.releaseGroupId != null -> coverArtService.downloadAlbumArt(mb.releaseGroupId, mb.releaseId)
            // So tem releaseId: usa o endpoint de release direto.
            else -> coverArtService.downloadAlbumArt(mb.releaseId!!)
        }
        return bytes?.let { artworkCacheManager.saveToAlbumCache(albumCacheKey, it).absolutePath }
    }

    /** PASSO 3.5: capa do iTunes/Deezer quando o Cover Art Archive nao tem. */
    private suspend fun capaDoFallback(artist: String, album: String, title: String, originalTitle: String?): String? {
        val albumCacheKey = artworkCacheManager.chaveDaCapa(artist, album, title)
        artworkCacheManager.getCachedAlbumArt(albumCacheKey)?.let {
            log("Capa encontrada no cache (Last.fm fallback): $albumCacheKey")
            return it.absolutePath
        }
        // "Rez Band - ..." no titulo do video: a banda pode ter esse nome no iTunes/Deezer
        // e outro no MusicBrainz/Discogs.
        val coverUrl = album.takeIf { it.isNotBlank() }
            ?.let { lastfmService.getAlbumCover(artist, it, listOfNotNull(LastfmService.artistaDoTitulo(originalTitle))) }
            ?: lastfmService.getTrackCover(artist, title)
        if (coverUrl == null) {
            log("Last.fm/fallback: nenhuma URL encontrada para $artist - $title")
            return null
        }
        log("Last.fm/fallback retornou URL: $coverUrl")
        return try {
            val conn = java.net.URL(coverUrl).openConnection() as java.net.HttpURLConnection
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) YTDown/1.0")
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.doInput = true
            conn.connect()
            val bytes = conn.inputStream.readBytes()
            if (bytes.isEmpty()) return null
            artworkCacheManager.saveToAlbumCache(albumCacheKey, bytes).absolutePath
                .also { log("Capa salva do Last.fm/fallback: ${bytes.size} bytes") }
        } catch (e: Exception) {
            LocalLogger.error("Erro ao baixar capa do fallback: ${e.message}", e, TAG)
            null
        }
    }

    /**
     * Preenche so o artista do album, sem MusicBrainz nem reescrever o resto.
     *
     * A biblioteca do aparelho e SAF: o `content://` vai para uma copia e so volta se o
     * arquivo mudou — sem isso o reparo regravaria a biblioteca inteira a cada rodada.
     */
    suspend fun completarArtistaDoAlbum(
        audioPath: String,
        campos: com.example.ytdown.core.artwork.CamposQueFaltam = com.example.ytdown.core.artwork.CamposQueFaltam(),
    ): Boolean = withContext(Dispatchers.IO) {
        if (!audioPath.startsWith("content://")) {
            return@withContext File(audioPath).isFile &&
                pythonMetadataBridge.completarArtistaDoAlbum(audioPath, campos)
        }
        val uri = android.net.Uri.parse(audioPath)
        // m4a sadio vai pelo descritor: sem as duas copias de ~4 MB por faixa pulada pelo Reparar Tags.
        tagsPeloDescritor.completarArtistaDoAlbum(uri, campos)?.let { return@withContext it }
        val crua = File.createTempFile("albumartist_", ".bin", context.cacheDir)
        var temp: File? = null
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                crua.outputStream().use { input.copyTo(it) }
            } ?: return@withContext false
            val cabecalho = lerCabecalho(crua)
            // m4a com ID3 colado na frente fica para o reparo completo, que o recorta.
            if (CabecalhoDeAudio.inicioDoMp4(cabecalho) != null) return@withContext false
            val ext = CabecalhoDeAudio.extensao(cabecalho) ?: return@withContext false
            temp = File(context.cacheDir, crua.nameWithoutExtension + ".$ext")
            crua.copyTo(temp, overwrite = true)
            if (!pythonMetadataBridge.completarArtistaDoAlbum(temp.absolutePath, campos)) return@withContext false
            // "wt" trunca: "w" deixava o fim do arquivo antigo colado no novo.
            context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                temp.inputStream().use { it.copyTo(output) }
            } ?: return@withContext false
            true
        } finally {
            crua.delete()
            temp?.delete()
        }
    }

    /** Duracao do audio em ms (arquivo ou content://), ou null se ilegivel. */
    suspend fun duracaoMs(audioPath: String): Long? = withContext(Dispatchers.IO) {
        metadataExtractor.extract(audioPath).duration.takeIf { it > 0L }
    }

    /**
     * Enriquece um arquivo acessivel so por `content://`: copia para o cache, roda o pipeline
     * na copia e devolve. Se a devolucao falhar, os metadados ainda ficam no banco.
     */
    private suspend fun processarViaSaf(
        safUri: String,
        originalTitle: String?,
        knownArtist: String?,
        knownAlbum: String?,
        forceEnrichment: Boolean,
        downloadId: String?,
        escolhido: MusicBrainzRecording?,
    ) = withContext(Dispatchers.IO) {
        val uri = android.net.Uri.parse(safUri)
        val entrada = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: Exception) {
            LocalLogger.error("SAF ilegível: $safUri", e, TAG)
            null
        } ?: return@withContext

        // Copia crua primeiro: o formato sai do CONTEUDO. O metadata.py escolhe o gravador pela
        // extensao, e tanto a URI (sem ponto) quanto o MediaStore (audio/mpeg para m4a estragado) mentem.
        val crua = File.createTempFile("enrich_", ".bin", context.cacheDir)
        var temp: File? = null
        try {
            entrada.use { input -> crua.outputStream().use { input.copyTo(it) } }
            val cabecalho = lerCabecalho(crua)
            val ext = CabecalhoDeAudio.extensao(cabecalho)
                ?: extensaoDoAudio(context.contentResolver.getType(uri), safUri)
            if (ext == null) {
                LocalLogger.warning("SAF com formato que o Mutagen nao grava: $safUri", tag = TAG)
                return@withContext
            }
            temp = File(context.cacheDir, crua.nameWithoutExtension + ".$ext")
            // m4a com ID3 colado na frente (bug antigo do chute ".mp3"): corta ate o `ftyp`.
            val inicio = CabecalhoDeAudio.inicioDoMp4(cabecalho)
            if (inicio != null) {
                crua.inputStream().use { input ->
                    input.skipNBytesCompat(inicio.toLong())
                    temp.outputStream().use { input.copyTo(it) }
                }
                LocalLogger.warning("m4a estragado recuperado ($inicio bytes de ID3 removidos): $safUri", tag = TAG)
            } else {
                crua.copyTo(temp, overwrite = true)
            }

            process(temp.absolutePath, originalTitle, knownArtist, knownAlbum, forceEnrichment, downloadId, escolhido)

            try {
                context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                    temp.inputStream().use { it.copyTo(output) }
                } ?: LocalLogger.warning("SAF sem stream de escrita: $safUri", tag = TAG)
            } catch (e: Exception) {
                LocalLogger.error("Metadados ficaram só no banco, SAF não aceitou escrita: $safUri", e, TAG)
            }
        } finally {
            crua.delete()
            temp?.delete()
        }
    }

    private fun lerCabecalho(arquivo: File): ByteArray = arquivo.inputStream().use { stream ->
        val buffer = ByteArray(CabecalhoDeAudio.BYTES_PARA_LER)
        var lidos = 0
        while (lidos < buffer.size) {
            val n = stream.read(buffer, lidos, buffer.size - lidos)
            if (n < 0) break
            lidos += n
        }
        buffer.copyOf(lidos)
    }

    /** skip() pode pular menos que o pedido; skipNBytes so existe no Android 13+. */
    private fun java.io.InputStream.skipNBytesCompat(n: Long) {
        var restante = n
        while (restante > 0) {
            val pulados = skip(restante)
            if (pulados > 0) {
                restante -= pulados
            } else {
                if (read() < 0) return
                restante--
            }
        }
    }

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
        android.util.Log.d(TAG, mensagem)
    }

    companion object {
        private const val TAG = "ImportProcessor"

        /**
         * Extensao da copia temporaria de um `content://`: pelo tipo MIME; sem ele, pelo nome
         * do documento. So os formatos que o metadata.py grava — fora disso, nulo.
         */
        fun extensaoDoAudio(mimeType: String?, safUri: String): String? {
            when (mimeType?.lowercase()) {
                "audio/mpeg", "audio/mp3" -> return "mp3"
                "audio/mp4", "audio/m4a", "audio/x-m4a" -> return "m4a"
            }
            if (mimeType != null && mimeType != "application/octet-stream") return null
            val nome = java.net.URLDecoder.decode(safUri.substringAfterLast('/'), "UTF-8")
            return nome.substringAfterLast('.', "").lowercase().takeIf { it in setOf("mp3", "m4a", "mp4") }
        }
    }
}
