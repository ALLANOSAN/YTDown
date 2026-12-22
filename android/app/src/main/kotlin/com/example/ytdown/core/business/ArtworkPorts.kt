package com.example.ytdown.core.business

import com.example.ytdown.core.artwork.CamposQueFaltam
import com.example.ytdown.core.artwork.FanArtTvService
import com.example.ytdown.core.artwork.PythonMetadataBridge
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.media.MediaImportProcessor
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.BuscaDeGravacao
import com.example.ytdown.services.BuscadorDeGravacao
import com.example.ytdown.services.CoverArtArchiveService
import com.example.ytdown.services.DatabaseService
import com.example.ytdown.services.LastfmService
import com.example.ytdown.utils.LocalLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject

/*
 * Fronteiras do enriquecimento de capas. O ArtworkEnricher dependia do PythonMetadataBridge
 * (Chaquopy, nao roda em unit test) e a varredura era inverificavel. Cada porta isola uma coisa externa.
 */

/** Busca no MusicBrainz. */
interface RecordingLookup {
    suspend fun buscar(title: String, artist: String): MusicBrainzRecording?

    /** Como [buscar], separando "nao existe" de "servidor nao respondeu" (para pausar as varreduras). */
    suspend fun consultar(title: String, artist: String): BuscaDeGravacao =
        buscar(title, artist)?.let { BuscaDeGravacao.Encontrada(it) } ?: BuscaDeGravacao.NaoEncontrada

    /** Com a duracao do arquivo, para separar versoes de mesmo titulo. */
    suspend fun consultar(title: String, artist: String, duracaoMs: Long?): BuscaDeGravacao =
        consultar(title, artist)
}

/** Outros nomes de um artista ("Rez Band" = Resurrection Band): limpam o prefixo "X - " do titulo. */
interface NomesDoArtista {
    suspend fun outrosNomes(artista: String): List<String>
}

/** Faixas ja conferidas numa rodada que pausou. So na memoria, o app fechado recomecava da faixa 1 (2,5 h). */
interface MemoriaDoReparo {
    fun conferidos(): Set<String>
    fun marcar(id: String)
    fun esquecer()
}

class MemoriaDoReparoEmMemoria : MemoriaDoReparo {
    private val ids = mutableSetOf<String>()
    override fun conferidos(): Set<String> = ids.toSet()
    override fun marcar(id: String) {
        ids += id
    }
    override fun esquecer() = ids.clear()
}

/** O celular tem internet agora? Sem ela o reparo pausa na hora, sem esperar tempo-limite. */
interface Conectividade {
    fun temInternet(): Boolean
}

object SempreConectado : Conectividade {
    override fun temInternet() = true
}

/** De onde vem imagem: Cover Art Archive, Last.fm/iTunes/Deezer e FanArt.tv. */
interface CoverSource {
    suspend fun capaDoRelease(releaseGroupId: String?, releaseId: String?): ByteArray?
    suspend fun capaAlternativa(artist: String, album: String, title: String): ByteArray?
    suspend fun fotoDoArtista(artistId: String): ByteArray?
}

/** Escrita de tag no arquivo (Mutagen, via Chaquopy). */
interface TagWriter {
    suspend fun gravar(
        path: String,
        title: String,
        artist: String,
        album: String,
        year: String?,
        albumArt: String?,
        trackNumber: String?,
        discNumber: String?,
    ): Boolean
}

/** Itens de audio da biblioteca. */
interface BibliotecaDeAudio {
    suspend fun itens(): List<DownloadItemEntity>
    suspend fun atualizar(item: DownloadItemEntity)
}

class RecordingLookupMusicBrainz @Inject constructor(
    private val buscador: BuscadorDeGravacao,
) : RecordingLookup {
    override suspend fun buscar(title: String, artist: String) =
        (consultar(title, artist) as? BuscaDeGravacao.Encontrada)?.gravacao

    // MusicBrainz com o Discogs de plano B.
    override suspend fun consultar(title: String, artist: String) = buscador.consultar(title, artist)

    override suspend fun consultar(title: String, artist: String, duracaoMs: Long?) =
        buscador.consultar(title, artist, duracaoMs)
}

class CoverSourcePadrao @Inject constructor(
    private val coverArtArchive: CoverArtArchiveService,
    private val lastfm: LastfmService,
    private val fanArt: FanArtTvService,
) : CoverSource {

    override suspend fun capaDoRelease(releaseGroupId: String?, releaseId: String?): ByteArray? =
        when {
            releaseGroupId != null -> coverArtArchive.downloadAlbumArt(releaseGroupId, releaseId)
            releaseId != null -> coverArtArchive.downloadAlbumArt(releaseId)
            else -> null
        }

    override suspend fun capaAlternativa(artist: String, album: String, title: String): ByteArray? =
        withContext(Dispatchers.IO) {
            // Titulo ainda no formato do video ("Rez Band - ..."): outro nome da banda.
            val nomeNoTitulo = listOfNotNull(LastfmService.artistaDoTitulo(title))
            val url = album.takeIf { it.isNotBlank() }?.let { lastfm.getAlbumCover(artist, it, nomeNoTitulo) }
                ?: lastfm.getTrackCover(artist, title)
                ?: return@withContext null
            baixar(url)
        }

    private fun baixar(url: String): ByteArray? =
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) YTDown/1.0")
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.doInput = true
            conn.connect()
            conn.inputStream.readBytes().takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            LocalLogger.error("Erro ao baixar capa alternativa: ${e.message}", tag = "CoverSource")
            null
        }

    override suspend fun fotoDoArtista(artistId: String): ByteArray? = fanArt.downloadArtistImage(artistId)
}

class TagWriterMutagen @Inject constructor(
    private val bridge: PythonMetadataBridge,
) : TagWriter {
    override suspend fun gravar(
        path: String,
        title: String,
        artist: String,
        album: String,
        year: String?,
        albumArt: String?,
        trackNumber: String?,
        discNumber: String?,
    ): Boolean = bridge.writeFullMetadata(path, title, artist, album, year, trackNumber, discNumber, albumArt)
}

class BibliotecaDeAudioRoom @Inject constructor(
    private val databaseService: DatabaseService,
) : BibliotecaDeAudio {
    override suspend fun itens() = databaseService.getLibraryAudios()
    override suspend fun atualizar(item: DownloadItemEntity) = databaseService.updateDownload(item)
}

/** Enriquecimento completo de um item (MusicBrainz + capa + Mutagen + banco). */
interface EnriquecedorDeItem {
    suspend fun enriquecer(
        audioPath: String,
        title: String?,
        artist: String?,
        album: String?,
        downloadId: String?,
    )

    suspend fun enriquecerCom(
        audioPath: String,
        gravacao: MusicBrainzRecording,
        title: String?,
        artist: String?,
        album: String?,
        downloadId: String?,
    ) = enriquecer(audioPath, title, artist, album, downloadId)

    /** Preenche so o que esta vazio: artista do album e, se [gravacao] trouxer, ano, faixa e disco. true se mudou. */
    suspend fun completarArtistaDoAlbum(audioPath: String, gravacao: MusicBrainzRecording? = null): Boolean = false

    /** Duracao do arquivo em ms, ou null se nao der para ler. */
    suspend fun duracaoMs(audioPath: String): Long? = null
}

class EnriquecedorViaImportProcessor @Inject constructor(
    private val processor: MediaImportProcessor,
) : EnriquecedorDeItem {
    override suspend fun enriquecer(audioPath: String, title: String?, artist: String?, album: String?, downloadId: String?) =
        processor.process(
            audioPath = audioPath,
            originalTitle = title,
            knownArtist = artist,
            knownAlbum = album,
            forceEnrichment = true,
            downloadId = downloadId,
        )

    override suspend fun enriquecerCom(
        audioPath: String,
        gravacao: MusicBrainzRecording,
        title: String?,
        artist: String?,
        album: String?,
        downloadId: String?,
    ) = processor.process(
        audioPath = audioPath,
        originalTitle = title,
        knownArtist = artist,
        knownAlbum = album,
        forceEnrichment = true,
        downloadId = downloadId,
        escolhido = gravacao,
    )

    override suspend fun completarArtistaDoAlbum(audioPath: String, gravacao: MusicBrainzRecording?): Boolean =
        processor.completarArtistaDoAlbum(
            audioPath,
            CamposQueFaltam(ano = gravacao?.year, faixa = gravacao?.trackNumber, disco = gravacao?.discNumber),
        )

    override suspend fun duracaoMs(audioPath: String): Long? = processor.duracaoMs(audioPath)
}
