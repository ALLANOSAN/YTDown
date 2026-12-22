package com.example.ytdown.core.business

import com.example.ytdown.core.artwork.FanArtTvService
import com.example.ytdown.core.artwork.PythonMetadataBridge
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.services.BuscaDeGravacao
import com.example.ytdown.services.CoverArtArchiveService
import com.example.ytdown.services.DatabaseService
import com.example.ytdown.services.LastfmService
import com.example.ytdown.services.MusicBrainzService
import com.example.ytdown.utils.LocalLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Fronteiras do enriquecimento de capas.
 *
 * O ArtworkEnricher dependia direto de sete colaboradores concretos, entre eles
 * o PythonMetadataBridge (que chama `Python.getInstance()` do Chaquopy e nao
 * roda em unit test). Com isso a varredura inteira era inverificavel — inclusive
 * o caso em que ela regravava a capa errada. Cada porta abaixo isola uma coisa
 * externa: rede, rede de imagem, e escrita de tag pelo Python.
 */

/** Busca no MusicBrainz. */
interface RecordingLookup {
    suspend fun buscar(title: String, artist: String): MusicBrainzRecording?

    /**
     * Como [buscar], separando "nao existe" de "servidor nao respondeu" — e
     * o que as varreduras usam para pausar com o MusicBrainz fora do ar. O
     * padrao nao sabe distinguir e trata nulo como nao encontrada.
     */
    suspend fun consultar(title: String, artist: String): BuscaDeGravacao =
        buscar(title, artist)?.let { BuscaDeGravacao.Encontrada(it) } ?: BuscaDeGravacao.NaoEncontrada

    /** Com a duracao do arquivo, para separar versoes de mesmo titulo. */
    suspend fun consultar(title: String, artist: String, duracaoMs: Long?): BuscaDeGravacao =
        consultar(title, artist)
}

/**
 * Outros nomes de um artista ("Rez Band" e a Resurrection Band): limpam o
 * prefixo "X - " que o YouTube poe no titulo. Vazio quando nao se sabe.
 */
interface NomesDoArtista {
    suspend fun outrosNomes(artista: String): List<String>
}

/**
 * Faixas ja conferidas numa rodada do reparo que pausou. Gravada no aparelho:
 * so na memoria, o app fechado pelo Android (ou reinstalado) fazia o reparo
 * seguinte recomecar da faixa 1 — 2,5 h para voltar ao mesmo ponto.
 */
interface MemoriaDoReparo {
    fun conferidos(): Set<String>
    fun marcar(id: String)
    fun esquecer()
}

class MemoriaDoReparoEmMemoria : MemoriaDoReparo {
    private val ids = mutableSetOf<String>()
    override fun conferidos(): Set<String> = ids.toSet()
    override fun marcar(id: String) {
        ids.add(id)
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

// --- Implementacoes de producao ---

class RecordingLookupMusicBrainz @Inject constructor(
    private val buscador: com.example.ytdown.services.BuscadorDeGravacao,
) : RecordingLookup {
    override suspend fun buscar(title: String, artist: String) =
        (consultar(title, artist) as? BuscaDeGravacao.Encontrada)?.gravacao

    // MusicBrainz com o Discogs de plano B.
    override suspend fun consultar(title: String, artist: String) =
        buscador.consultar(title, artist)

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

    override suspend fun capaAlternativa(
        artist: String,
        album: String,
        title: String,
    ): ByteArray? = withContext(Dispatchers.IO) {
        // Titulo ainda no formato do video ("Rez Band - ..."): outro nome da banda.
        val nomeNoTitulo = listOfNotNull(LastfmService.artistaDoTitulo(title))
        val url = (if (album.isNotBlank()) lastfm.getAlbumCover(artist, album, nomeNoTitulo) else null)
            ?: lastfm.getTrackCover(artist, title)
            ?: return@withContext null
        try {
            val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            conn.setRequestProperty(
                "User-Agent", "Mozilla/5.0 (Linux; Android 14) YTDown/1.0"
            )
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.doInput = true
            conn.connect()
            conn.inputStream.readBytes().takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            LocalLogger.error("Erro ao baixar capa alternativa: ${e.message}", tag = "CoverSource")
            null
        }
    }

    override suspend fun fotoDoArtista(artistId: String): ByteArray? =
        fanArt.downloadArtistImage(artistId)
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
    ): Boolean = bridge.writeFullMetadata(
        path = path,
        title = title,
        artist = artist,
        album = album,
        year = year,
        albumArt = albumArt,
        trackNumber = trackNumber,
        discNumber = discNumber,
    )
}

class BibliotecaDeAudioRoom @Inject constructor(
    private val databaseService: DatabaseService,
) : BibliotecaDeAudio {
    override suspend fun itens() = databaseService.getLibraryAudios()
    override suspend fun atualizar(item: DownloadItemEntity) =
        databaseService.updateDownload(item)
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

    /**
     * Preenche so o que esta vazio: artista do album e, se [gravacao] trouxer,
     * ano, faixa e disco. true se o arquivo mudou.
     */
    suspend fun completarArtistaDoAlbum(audioPath: String, gravacao: MusicBrainzRecording? = null): Boolean = false

    /** Duracao do arquivo em ms, ou null se nao der para ler. */
    suspend fun duracaoMs(audioPath: String): Long? = null
}

class EnriquecedorViaImportProcessor @Inject constructor(
    private val processor: com.example.ytdown.core.media.MediaImportProcessor,
) : EnriquecedorDeItem {
    override suspend fun enriquecer(
        audioPath: String,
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
            com.example.ytdown.core.artwork.CamposQueFaltam(
                ano = gravacao?.year,
                faixa = gravacao?.trackNumber,
                disco = gravacao?.discNumber,
            ),
        )

    override suspend fun duracaoMs(audioPath: String): Long? = processor.duracaoMs(audioPath)
}
