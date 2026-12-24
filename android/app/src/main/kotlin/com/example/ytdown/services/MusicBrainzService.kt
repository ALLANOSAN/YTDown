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
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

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
        private const val BASE = "https://musicbrainz.org/ws/2"
        private const val REQUEST_DELAY_MS = 1100L

        // 5 tentativas com espera crescente (~15 s no total): o 503 do
        // MusicBrainz dura minutos, e 3 em ~4,5 s deixavam o reparo sem fonte.
        private const val MAX_TENTATIVAS = 5
        private const val BACKOFF_MS = 1500L

        /** Secondary-types que nunca sao o album de origem da faixa. */
        private val TIPOS_REJEITADOS = setOf("compilation", "live")

        /** MBID fixo do artista especial "Various Artists" no MusicBrainz. */
        private const val VARIOUS_ARTISTS_MBID = "89ad4ac3-39f7-470e-963a-56509c546377"

        /**
         * O titulo sem "The " no comeco, ou null se nao comeca assim. So o artigo
         * ingles: "O"/"A" fazem parte do nome com mais frequencia ("O Segredo").
         */
        internal fun semArtigoInicial(title: String): String? {
            val limpo = MetadataUtils.tituloParaBusca(title).trim()
            if (!limpo.startsWith("the ", ignoreCase = true)) return null
            return limpo.substring(4).trim().ifBlank { null }
        }

        private fun escapeLucenePhrase(value: String): String =
            value.replace("\\", "\\\\").replace("\"", "\\\"")

        /**
         * Le a resposta de busca distinguindo estrangulamento de ausencia real. O rate limit
         * vem como `{"error": "...busy..."}`, as vezes com HTTP 200; colapsar isso em "sem
         * resultado" fazia a banda parecer inexistente de forma intermitente.
         */
        internal fun parseSearchResponse(body: String?, httpCode: Int): SearchOutcome {
            val json = body?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (json?.has("error") == true || httpCode !in 200..299) return SearchOutcome.RateLimited
            val recordings = json?.optJSONArray("recordings")
            return if (recordings == null || recordings.length() == 0) SearchOutcome.Empty else SearchOutcome.Ok(recordings)
        }

        /** Todos os pares (recording, release) das gravacoes que passam em [aceita]. */
        private fun pares(recordings: JSONArray, aceita: (JSONObject) -> Boolean): List<ReleaseChoice> =
            objetos(recordings).filter(aceita).flatMap { recording ->
                objetos(recording.optJSONArray("releases")).map { ReleaseChoice(recording, it) }
            }

        private fun objetos(array: JSONArray?): List<JSONObject> =
            if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optJSONObject(it) }

        /** Distancia entre a duracao da gravacao e a do arquivo; sem uma das duas, vai para o fim. */
        private fun distanciaDeTempo(par: ReleaseChoice, duracaoMs: Long?): Long {
            val dela = par.recording.optLong("length", 0L)
            return if (duracaoMs == null || duracaoMs <= 0 || dela <= 0) Long.MAX_VALUE else abs(dela - duracaoMs)
        }

        /** Data vazia vai para o fim: sem data nao da para provar que e a origem. */
        private fun data(par: ReleaseChoice): String = par.release.optString("date").ifBlank { "9999" }

        private fun ehOriginal(release: JSONObject): Boolean =
            secondaryTypes(release).none { it in TIPOS_REJEITADOS } && !deVariosArtistas(release)

        /**
         * Escolhe de qual gravacao/lancamento a faixa saiu originalmente: percorre todos os
         * pares (recording, release), descarta coletanea/ao vivo e fica com o mais antigo.
         * Pegar `recordings[0]` gravava "The Very Best Of Whitecross" como album.
         * So valem recordings com o titulo buscado: titulo generico casava outra musica
         * ("Baby Back Now" numa busca por "Now!" dos Scorpions).
         */
        internal fun pickOriginalRecording(
            recordings: JSONArray,
            artist: String,
            title: String,
            duracaoMs: Long? = null,
            marcaAoVivo: String? = null,
        ): ReleaseChoice? {
            // chaveDeTitulo e nao equals cru: o album de origem do "Judas' Kiss" usa U+2019.
            val chave = MetadataUtils.chaveDeTitulo(title)
            // Nenhum titulo exato (ex.: "(stereo)"): aceita o titulo seguido de sufixo de versao.
            // "Vale tudo" devolvia outra musica da mesma banda e o arquivo ganhava o titulo dela.
            val pares = pares(recordings) { MetadataUtils.chaveDeTitulo(it.optString("title")) == chave }
                .ifEmpty { pares(recordings) { tituloComSufixoDeVersao(it.optString("title"), title) } }
            // `artist:"Queen"` e frase Lucene e casa "Queen Latifah": sem conferir o credito,
            // a gravacao de OUTRO artista vencia. Nenhum do artista buscado: nao ha match.
            val doArtistaTodos = pares.filter { artistaBate(it.recording, artist) }
            if (doArtistaTodos.isEmpty()) return null
            val duracao = duracaoMs?.takeIf { it > 0 }
            // A duracao separa versoes de mesmo titulo ("Blackout" de 1982, Comeblack, Unplugged).
            val doArtista = duracao
                ?.let { d -> doArtistaTodos.filter { duracaoBate(it.recording, d) }.ifEmpty { doArtistaTodos } }
                ?: doArtistaTodos
            // Titulo marcado como ao vivo: o ao vivo e o certo (19 do Unplugged iam para estudio).
            // Sem filtro de duracao: o video do Unplugged costuma vir cortado.
            if (marcaAoVivo != null) {
                val vivos = doArtistaTodos.filter { "live" in secondaryTypes(it.release) }
                if (vivos.isNotEmpty()) {
                    // "Wind of Change" tem 13 ao vivo com o mesmo tempo: o disco com o nome da
                    // marca ("Unplugged") vence; depois o tempo mais proximo; depois a data.
                    val palavras = MetadataUtils.normalizeForMatch(marcaAoVivo)
                        .split(Regex("""\W+""")).filter { it.length >= 4 && it !in setOf("live", "vivo") }
                    return vivos.sortedWith(
                        compareByDescending<ReleaseChoice> { par ->
                            val nome = MetadataUtils.normalizeForMatch(tituloDoAlbum(par.release))
                            palavras.isNotEmpty() && palavras.all { it in nome }
                        }.thenBy { distanciaDeTempo(it, duracaoMs) }.thenBy(::data)
                    ).first()
                }
            }
            val originais = doArtista.filter { ehOriginal(it.release) }
            // Single do mesmo ano e mais antigo que a reemissao de estudio (e o original esta
            // sem data): album de estudio vence; sem ele, qualquer original; senao a coletanea.
            val albuns = originais.filter { primaryType(it.release) == "album" }
            // A duracao separa VERSOES, nao lancamentos da mesma gravacao: "Is There Anybody There"
            // tem 238 s no video e 247 s no Lovedrive. Sem album nem ao vivo no tempo, vale o
            // album original de tempo mais proximo.
            if (albuns.isEmpty() && duracao != null &&doArtista.none { "live" in secondaryTypes(it.release) }) {
                doArtistaTodos
                    .filter { primaryType(it.release) == "album" && ehOriginal(it.release) }
                    .minWithOrNull(compareBy<ReleaseChoice> { distanciaDeTempo(it, duracaoMs) }.thenBy(::data))
                    ?.let { return it }
            }
            return albuns.ifEmpty { originais }.ifEmpty { doArtista }.minByOrNull(::data)
        }

        /**
         * A gravacao tem a duracao do arquivo? Tolerancia de 5 s ou 3% (o maior): o video
         * costuma ter silencio ou vinheta a mais. Gravacao sem duracao nao e descartada.
         */
        internal fun duracaoBate(recording: JSONObject, duracaoMs: Long): Boolean {
            val dela = recording.optLong("length", 0L)
            return dela <= 0L || abs(dela - duracaoMs) <= maxOf(5_000L, duracaoMs * 3 / 100)
        }

        /** "Love of My Life (stereo)" / "[Remastered]" / " - Live" ainda sao "Love of My Life". */
        internal fun tituloComSufixoDeVersao(encontrado: String, buscado: String): Boolean {
            val e = MetadataUtils.normalizeForMatch(encontrado.trim())
            val b = MetadataUtils.normalizeForMatch(buscado.trim())
            if (b.isEmpty() || !e.startsWith(b)) return false
            val resto = e.substring(b.length).trimStart()
            return resto.isEmpty() || resto.first() in "([-"
        }

        /**
         * O artista buscado e um dos creditados? Sem artista buscado (fallback so por titulo)
         * qualquer um vale. "The " e ignorado: "The Scorpions" / "Scorpions".
         */
        internal fun artistaBate(recording: JSONObject, artist: String): Boolean {
            if (artist.isBlank()) return true
            val creditos = recording.optJSONArray("artist-credit") ?: return true
            val buscado = MetadataUtils.chaveDeArtista(artist)
            return objetos(creditos).any { c ->
                val nome = c.optJSONObject("artist")?.optString("name")?.ifBlank { null } ?: c.optString("name")
                MetadataUtils.chaveDeArtista(nome) == buscado
            }
        }

        /**
         * O `artist` do credito que corresponde ao buscado; sem buscado, o primeiro.
         * A tag recebia sempre o primeiro: "Klaus Meine & Scorpions" ia para "Klaus Meine".
         */
        internal fun creditoDoArtista(recording: JSONObject, artist: String): JSONObject? {
            val artistas = objetos(recording.optJSONArray("artist-credit") ?: return null)
                .mapNotNull { it.optJSONObject("artist") }
            val buscado = MetadataUtils.chaveDeArtista(artist)
            return artistas.firstOrNull { artist.isNotBlank() && MetadataUtils.chaveDeArtista(it.optString("name")) == buscado }
                ?: artistas.firstOrNull()
        }

        /** Nome do disco, nao da edicao: "Humanity Hour I" e "Humanity - Hour I" partiam o album em dois. */
        internal fun tituloDoAlbum(release: JSONObject): String =
            release.optJSONObject("release-group")?.optString("title")?.ifBlank { null }
                ?: release.optString("title")

        /** Coletanea de varios artistas nem sempre tem o tipo "compilation" ("96% Puddel Rock"). */
        internal fun deVariosArtistas(release: JSONObject): Boolean =
            objetos(release.optJSONArray("artist-credit")).any { credito ->
                val artista = credito.optJSONObject("artist")
                artista?.optString("id") == VARIOUS_ARTISTS_MBID ||
                    artista?.optString("name").equals("Various Artists", ignoreCase = true)
            }

        internal fun secondaryTypes(release: JSONObject): List<String> {
            val tipos = release.optJSONObject("release-group")?.optJSONArray("secondary-types") ?: return emptyList()
            return (0 until tipos.length()).map { tipos.optString(it).lowercase() }
        }

        internal fun primaryType(release: JSONObject): String =
            release.optJSONObject("release-group")?.optString("primary-type")?.lowercase().orEmpty()

        /** Query Lucene de recording. Sem artista a clausula sai: `artist:""` depende do servidor. */
        internal fun buildRecordingQuery(title: String, artist: String): String {
            val recording = "recording:\"${escapeLucenePhrase(title.trim())}\""
            val cleanArtist = artist.trim()
            if (cleanArtist.isEmpty()) return recording
            return "$recording AND artist:\"${escapeLucenePhrase(cleanArtist)}\""
        }

        // limit=100: o padrao (25) devolveu 25 de 141 gravacoes de "Wind of Change" e nenhuma
        // trazia o Crazy World, entao a coletanea vencia.
        private fun urlDeBusca(title: String, artist: String): String =
            "$BASE/recording/?query=${URLEncoder.encode(buildRecordingQuery(title, artist), "UTF-8")}" +
                "&fmt=json&limit=100&inc=artists+releases+release-groups"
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
        val semArtigo = semArtigoInicial(semMarca) ?: return primeira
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
            val encontrados = when (val busca = buscarComRetentativa(urlDeBusca(titulo, artist))) {
                is SearchOutcome.Ok -> busca.recordings
                SearchOutcome.Empty -> return@withContext BuscaDeGravacao.NaoEncontrada
                SearchOutcome.RateLimited -> return@withContext BuscaDeGravacao.SemResposta
            }
            val escolha = pickOriginalRecording(encontrados, artist, titulo, duracaoMs, aoVivo)
                ?: return@withContext BuscaDeGravacao.NaoEncontrada
            val item = escolha.recording
            val release = escolha.release
            val credito = creditoDoArtista(item, artist)
            val (faixa, disco) = faixaEDisco(release.optString("id"), item.optString("id"))
            BuscaDeGravacao.Encontrada(
                MusicBrainzRecording(
                    title = item.optString("title"),
                    artist = credito?.optString("name")
                        ?: item.optJSONArray("artist-credit")?.optJSONObject(0)?.optString("name")
                        ?: artist,
                    album = tituloDoAlbum(release),
                    releaseId = release.optString("id"),
                    releaseGroupId = release.optJSONObject("release-group")?.optString("id"),
                    artistId = credito?.optString("id"),
                    year = release.optString("date").takeIf { it.length >= 4 }?.substring(0, 4),
                    trackNumber = faixa,
                    discNumber = disco,
                )
            )
        } catch (e: Exception) {
            // Rede caiu ou resposta ilegivel: nao da para dizer que a faixa nao existe.
            LocalLogger.debug("MusicBrainz sem resposta: ${e.message}", tag = "MusicBrainz")
            BuscaDeGravacao.SemResposta
        }
    }

    /**
     * Busca de recording com retentativa: sob rate limit a resposta e um corpo de erro,
     * as vezes com HTTP 200, e desistir na primeira fazia a banda parecer inexistente.
     * Devolve [SearchOutcome.RateLimited] quando as tentativas acabam.
     */
    private suspend fun buscarComRetentativa(url: String): SearchOutcome {
        repeat(MAX_TENTATIVAS) { tentativa ->
            delay(if (tentativa == 0) REQUEST_DELAY_MS else BACKOFF_MS * tentativa)
            // Rede caiu (excecao): sem resposta ja, como antes da refatoracao. Repetir 5x
            // levava ~16 s por faixa e o disjuntor so abria depois de ~50 s.
            val resposta = runCatching { http.get(url) }.getOrNull() ?: return SearchOutcome.RateLimited
            val resultado = parseSearchResponse(resposta.body, resposta.code)
            if (resultado != SearchOutcome.RateLimited) return resultado
        }
        return SearchOutcome.RateLimited
    }

    /**
     * Opcoes de album para a correcao de uma faixa (ver [candidatosDeAlbum]). `null` quando o
     * MusicBrainz nao respondeu, lista vazia quando nao achou: a tela pede nova tentativa.
     */
    suspend fun buscarCandidatos(title: String, artist: String): List<CandidatoDeAlbum>? {
        val primeira = buscarCandidatosUmaVez(title, artist)
        if (primeira == null || primeira.isNotEmpty()) return primeira
        val semArtigo = semArtigoInicial(MetadataUtils.tituloParaBusca(title)) ?: return primeira
        return buscarCandidatosUmaVez(semArtigo, artist)
    }

    private suspend fun buscarCandidatosUmaVez(title: String, artist: String): List<CandidatoDeAlbum>? = withContext(io) {
        val titulo = MetadataUtils.tituloParaBusca(title)
        when (val busca = buscarComRetentativa(urlDeBusca(titulo, artist))) {
            is SearchOutcome.Ok -> candidatosDeAlbum(busca.recordings, artist, titulo)
            SearchOutcome.Empty -> emptyList()
            SearchOutcome.RateLimited -> null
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

    /** Numero da faixa e do disco (null se for o 1) da gravacao dentro do lancamento. */
    private suspend fun faixaEDisco(releaseId: String, recordingId: String): Pair<String?, String?> {
        delay(REQUEST_DELAY_MS)
        val media = fetchJsonComRetentativa("$BASE/release/$releaseId?inc=recordings+media&fmt=json")
            ?.optJSONArray("media")
        for (medium in objetos(media)) {
            val track = objetos(medium.optJSONArray("tracks"))
                .firstOrNull { it.optJSONObject("recording")?.optString("id") == recordingId } ?: continue
            return track.optString("number") to medium.optInt("position", 1).toString().takeIf { it != "1" }
        }
        return null to null
    }

    /**
     * GET com as mesmas retentativas da busca. O lookup do release desistia no primeiro 503
     * e a faixa ficava sem numero: com 10 de 14 pedidos recusados (14/12), era o caso comum.
     */
    private suspend fun fetchJsonComRetentativa(urlString: String): JSONObject? {
        for (tentativa in 0 until MAX_TENTATIVAS) {
            if (tentativa > 0) delay(BACKOFF_MS * tentativa)
            val resposta = runCatching { http.get(urlString) }.getOrNull() ?: continue
            val json = resposta.body?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (resposta.code == 200 && json != null && !json.has("error")) return json
            // 404 e definitivo: o release nao existe, tentar de novo nao muda.
            if (resposta.code == 404) return null
        }
        return null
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
}
