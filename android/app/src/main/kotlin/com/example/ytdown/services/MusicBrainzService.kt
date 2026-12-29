package com.example.ytdown.services

import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MusicBrainz: origem das tags da biblioteca (https://musicbrainz.org/doc/MusicBrainz_API).
 * Rate limit obrigatorio de 1 pedido por segundo, com User-Agent identificado.
 * Usa /ws/2/recording (faixa e lancamento de origem) e /ws/2/release (numero da faixa).
 */
@Singleton
class MusicBrainzService internal constructor(
    private val http: MusicBrainzHttpClient,
    private val io: CoroutineDispatcher,
) {

    @Inject
    constructor() : this(OkHttpMusicBrainzClient(userAgent = USER_AGENT), Dispatchers.IO)

    private val httpBusca = HttpDoMusicBrainz(http)

    /** Resultado da leitura de uma resposta de busca do MusicBrainz. */
    internal sealed interface SearchOutcome {
        data class Ok(val recordings: JSONArray) : SearchOutcome
        data object RateLimited : SearchOutcome
        data object Empty : SearchOutcome
    }

    /** Par (recording, release) escolhido como origem da faixa. */
    internal data class ReleaseChoice(val recording: JSONObject, val release: JSONObject)

    companion object {
        private const val USER_AGENT = "YTDown/1.0.0 (allanosan@email.com)"
    }

    suspend fun searchRecording(title: String, artist: String): MusicBrainzRecording? =
        (consultarRecording(title, artist) as? BuscaDeGravacao.Encontrada)?.gravacao

    /**
     * Como [searchRecording], mas separa "nao existe" de "nao respondeu": com os dois nulos
     * o reparo nao via o servidor fora e seguia faixa por faixa, ~15 s cada.
     */
    suspend fun consultarRecording(title: String, artist: String, duracaoMs: Long? = null): BuscaDeGravacao {
        // "(MTV Unplugged)" sai da busca mas vira preferencia pelo ao vivo na escolha.
        val aoVivo = MetadataUtils.marcaDeAoVivo(title)
        val semMarca = MetadataUtils.semMarcaDeAoVivo(title)
        val primeira = consultarRecordingUmaVez(semMarca, artist, duracaoMs, aoVivo)
        if (primeira != BuscaDeGravacao.NaoEncontrada) return primeira
        // "The Death Of The Dying" no YouTube e "Death of the Dying" no MusicBrainz.
        val semArtigo = MusicBrainzService.semArtigoInicial(semMarca) ?: return primeira
        return consultarRecordingUmaVez(semArtigo, artist, duracaoMs, aoVivo)
    }

    private suspend fun consultarRecordingUmaVez(
        title: String,
        artist: String,
        duracaoMs: Long?,
        aoVivo: String?,
    ): BuscaDeGravacao = withContext(io) {
        // Sem a marcacao de versao do YouTube na query E no picker: com ela a frase
        // Lucene nao casava e o titulo exato do recording nunca batia.
        val titulo = MetadataUtils.tituloParaBusca(title)
        try {
            val encontrados = when (val busca = httpBusca.buscarComRetentativa(httpBusca.urlDeBusca(titulo, artist))) {
                is MusicBrainzService.SearchOutcome.Ok -> busca.recordings
                MusicBrainzService.SearchOutcome.Empty -> return@withContext BuscaDeGravacao.NaoEncontrada
                MusicBrainzService.SearchOutcome.RateLimited -> return@withContext BuscaDeGravacao.SemResposta
            }
            val (item, release) = MusicBrainzService.pickOriginalRecording(encontrados, artist, titulo, duracaoMs, aoVivo)
                ?: return@withContext BuscaDeGravacao.NaoEncontrada
            val credito = MusicBrainzService.creditoDoArtista(item, artist)
            val (faixa, disco) = faixaEDisco(release.optString("id"), item.optString("id"))
            BuscaDeGravacao.Encontrada(
                MusicBrainzRecording(
                    title = item.optString("title"),
                    artist = credito?.optString("name")
                        ?: item.optJSONArray("artist-credit")?.optJSONObject(0)?.optString("name")
                        ?: artist,
                    album = MusicBrainzService.tituloDoAlbum(release),
                    releaseId = release.optString("id"),
                    releaseGroupId = release.optJSONObject("release-group")?.optString("id"),
                    artistId = credito?.optString("id"),
                    year = release.optString("date").takeIf { it.length >= 4 }?.substring(0, 4),
                    trackNumber = faixa,
                    discNumber = disco,
                ),
            )
        } catch (e: Exception) {
            // Rede caiu ou resposta ilegivel: nao da para dizer que a faixa nao existe.
            LocalLogger.debug("MusicBrainz sem resposta: ${e.message}", tag = "MusicBrainz")
            BuscaDeGravacao.SemResposta
        }
    }

    /**
     * Opcoes de album para a correcao de uma faixa (ver [candidatosDeAlbum]). `null` quando o
     * MusicBrainz nao respondeu, lista vazia quando nao achou: a tela pede nova tentativa.
     */
    suspend fun buscarCandidatos(title: String, artist: String): List<CandidatoDeAlbum>? {
        val primeira = buscarCandidatosUmaVez(title, artist)
        if (primeira == null || primeira.isNotEmpty()) return primeira
        val semArtigo = MusicBrainzService.semArtigoInicial(MetadataUtils.tituloParaBusca(title)) ?: return primeira
        return buscarCandidatosUmaVez(semArtigo, artist)
    }

    private suspend fun buscarCandidatosUmaVez(title: String, artist: String): List<CandidatoDeAlbum>? = withContext(io) {
        val titulo = MetadataUtils.tituloParaBusca(title)
        when (val busca = httpBusca.buscarComRetentativa(httpBusca.urlDeBusca(titulo, artist))) {
            is MusicBrainzService.SearchOutcome.Ok ->
                MusicBrainzService.candidatosDeAlbum(busca.recordings, artist, titulo)
            MusicBrainzService.SearchOutcome.Empty -> emptyList()
            MusicBrainzService.SearchOutcome.RateLimited -> null
        }
    }

    /** O candidato escolhido como [MusicBrainzRecording], com faixa e disco do lancamento. */
    suspend fun gravacaoDoCandidato(candidato: CandidatoDeAlbum): MusicBrainzRecording = withContext(io) {
        val (faixa, disco) = faixaEDisco(candidato.releaseId, candidato.recordingId)
        MusicBrainzRecording(
            title = candidato.titulo,
            artist = candidato.artista,
            album = candidato.album,
            releaseId = candidato.releaseId,
            releaseGroupId = candidato.releaseGroupId,
            artistId = candidato.artistaId,
            year = candidato.ano,
            trackNumber = faixa,
            discNumber = disco,
        )
    }

    /**
     * Numero da faixa e do disco (null se for o 1) da gravacao dentro do lancamento.
     *
     * (null, null) so quando o lookup de /release falhou (503 esgotado, 404, corpo sem
     * media): a gravacao existe, mas os numeros nao foram lidos. Lancamento valido sem
     * a faixa devolve ("", "") — numero desconhecido de proposito, que o chamador
     * grava como "apaga". Os dois nao podem se confundir.
     */
    private suspend fun faixaEDisco(releaseId: String, recordingId: String): Pair<String?, String?> {
        delay(REQUEST_DELAY_MS)
        val media = httpBusca.fetchJsonComRetentativa(httpBusca.urlDoRelease(releaseId))
            ?.optJSONArray("media")
            ?: return null to null
        for (medium in MusicBrainzService.objetos(media)) {
            val track = MusicBrainzService.objetos(medium.optJSONArray("tracks"))
                .firstOrNull { it.optJSONObject("recording")?.optString("id") == recordingId } ?: continue
            return track.optString("number") to medium.optInt("position", 1).toString().takeIf { it != "1" }
        }
        return "" to ""
    }
}

/**
 * Desfecho de uma busca de gravacao no MusicBrainz. [SemResposta] (503 esgotado, rede
 * fora) nao e [NaoEncontrada]: so a segunda diz algo sobre a faixa.
 */
sealed interface BuscaDeGravacao {
    /** [recusadoPeloMusicBrainz]: veio do Discogs porque o MusicBrainz recusou. */
    data class Encontrada(
        val gravacao: MusicBrainzRecording,
        val recusadoPeloMusicBrainz: Boolean = false,
    ) : BuscaDeGravacao
    data object NaoEncontrada : BuscaDeGravacao
    data object SemResposta : BuscaDeGravacao

    /** O MusicBrainz nao respondeu, mas o Discogs respondeu que nao tem: as fontes nao cairam. */
    data object RecusadaSemAchado : BuscaDeGravacao
}
