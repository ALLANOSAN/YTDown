package com.example.ytdown.services

import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MusicBrainz Service — origem das tags da biblioteca.
 *
 * Documentação oficial: https://musicbrainz.org/doc/MusicBrainz_API
 *
 * Rate Limit: 1 request por segundo (OBRIGATÓRIO)
 * User-Agent: Obrigatório para identificação
 *
 * Endpoints utilizados:
 * - /ws/2/recording - Identifica a faixa e o lançamento de origem
 * - /ws/2/artist - Resolve o mbid do artista pelo nome
 * - /ws/2/artist/{mbid} - Tags e gêneros do artista (MetadataFixWorker)
 *
 * A busca por área, release-group e tag saiu junto com a aba de descoberta:
 * eram usadas só por ela, e endpoint sem chamador vira código que ninguém
 * exercita mas todo mundo precisa manter.
 */
@Singleton
class MusicBrainzService internal constructor(
    private val http: MusicBrainzHttpClient,
    private val io: CoroutineDispatcher,
) {

    @Inject
    constructor() : this(
        OkHttpMusicBrainzClient(userAgent = USER_AGENT),
        Dispatchers.IO,
    )

    /** Resultado da leitura de uma resposta de busca do MusicBrainz. */
    internal sealed interface SearchOutcome {
        data class Ok(val recordings: JSONArray) : SearchOutcome
        data object RateLimited : SearchOutcome
        data object Empty : SearchOutcome
    }

    /** Par (recording, release) escolhido como origem da faixa. */
    internal data class ReleaseChoice(
        val recording: JSONObject,
        val release: JSONObject,
    )

    companion object {
        private const val USER_AGENT = "YTDown/1.0.0 (allanosan@email.com)"
        private const val BASE = "https://musicbrainz.org/ws/2"
        private const val REQUEST_DELAY_MS = 1100L
        // 5 tentativas com espera crescente (~15 s no total): o 503 do
        // MusicBrainz dura minutos, e 3 em ~4,5 s deixavam o reparo sem fonte.
        private const val MAX_TENTATIVAS = 5
        private const val BACKOFF_MS = 1500L

        /**
         * O titulo sem "The " no comeco, ou null se nao comeca assim. So o
         * artigo ingles: "O"/"A" em portugues fazem parte do nome com mais
         * frequencia ("O Segredo", "A Resposta") e o MusicBrainz os mantem.
         */
        internal fun semArtigoInicial(title: String): String? {
            val limpo = MetadataUtils.tituloParaBusca(title).trim()
            if (!limpo.startsWith("the ", ignoreCase = true)) return null
            return limpo.substring(4).trim().ifBlank { null }
        }

        private fun escapeLucenePhrase(value: String): String =
            value.replace("\\", "\\\\").replace("\"", "\\\"")

        /**
         * Monta a query Lucene de recording. Sem artista a cláusula é omitida —
         * buscar `artist:""` depende de o servidor tolerar frase vazia.
         */
        /**
         * Le a resposta de busca distinguindo estrangulamento de ausencia real.
         *
         * O MusicBrainz responde ao rate limit com `{"error": "...busy..."}` — e
         * nem sempre com status 5xx: a mesma query devolveu 503 com corpo valido
         * e 200 com corpo de erro. Colapsar os dois em "sem resultado" fazia a
         * banda parecer inexistente de forma intermitente.
         */
        internal fun parseSearchResponse(body: String?, httpCode: Int): SearchOutcome {
            val json = body?.takeIf { it.isNotBlank() }?.let {
                runCatching { JSONObject(it) }.getOrNull()
            }
            if (json != null && json.has("error")) return SearchOutcome.RateLimited
            if (httpCode !in 200..299) return SearchOutcome.RateLimited
            val recordings = json?.optJSONArray("recordings") ?: return SearchOutcome.Empty
            if (recordings.length() == 0) return SearchOutcome.Empty
            return SearchOutcome.Ok(recordings)
        }

        /**
         * Escolhe de qual gravacao/lancamento a faixa saiu originalmente.
         *
         * A coletanea nem sempre esta dentro de um recording: para "Enough Is
         * Enough" do Whitecross cada recording traz um release so, e o primeiro
         * da lista e "The Very Best Of Whitecross". Pegar `recordings[0]`
         * gravava a coletanea como album. A selecao percorre todos os pares
         * (recording, release), descarta os tipos rejeitados e fica com a data
         * mais antiga — o lancamento original, nao a regravacao nem a coletanea.
         *
         * Titulo generico casa por aproximacao com outra musica ("Baby Back Now"
         * numa busca por "Now!" dos Scorpions, de 1965): sem conferir o titulo
         * do recording, a mais antiga vencia. So valem recordings com o titulo
         * buscado; sem nenhum, vale tudo (melhor que album vazio).
         */
        internal fun pickOriginalRecording(
            recordings: JSONArray,
            artist: String,
            title: String,
            duracaoMs: Long? = null,
            marcaAoVivo: String? = null,
        ): ReleaseChoice? {
            val pares = mutableListOf<ReleaseChoice>()
            for (i in 0 until recordings.length()) {
                val recording = recordings.optJSONObject(i) ?: continue
                // chaveDeTitulo e nao equals cru: a busca vai com apostrofo
                // ASCII e o album de origem do "Judas' Kiss" usa U+2019 — so a
                // coletanea casava e virava o album.
                if (MetadataUtils.chaveDeTitulo(recording.optString("title")) !=
                    MetadataUtils.chaveDeTitulo(title)
                ) continue
                val releases = recording.optJSONArray("releases") ?: continue
                for (j in 0 until releases.length()) {
                    releases.optJSONObject(j)?.let { pares.add(ReleaseChoice(recording, it)) }
                }
            }
            // Nenhum titulo exato (ex.: sufixo "(stereo)"): aceita o titulo
            // buscado seguido de sufixo de versao. "Vale tudo" devolvia outra
            // musica da mesma banda e o arquivo ganhava o titulo dela.
            if (pares.isEmpty()) {
                for (i in 0 until recordings.length()) {
                    val recording = recordings.optJSONObject(i) ?: continue
                    if (!tituloComSufixoDeVersao(recording.optString("title"), title)) continue
                    val releases = recording.optJSONArray("releases") ?: continue
                    for (j in 0 until releases.length()) {
                        releases.optJSONObject(j)?.let { pares.add(ReleaseChoice(recording, it)) }
                    }
                }
            }
            if (pares.isEmpty()) return null
            // `artist:"Queen"` e frase Lucene: casa "Queen Latifah" e "The Queen
            // Tribute Band". Sem conferir o credito, a gravacao mais antiga de
            // OUTRO artista vencia e sobrescrevia titulo e artista do arquivo.
            // Nenhum do artista buscado: nao ha match. Quem chama mantem o que
            // ja sabia (ou tenta o fallback so por titulo, que confere o artista).
            val doArtistaTodos = pares.filter { artistaBate(it.recording, artist) }
            if (doArtistaTodos.isEmpty()) return null
            // Duracao do arquivo separa versoes com o mesmo titulo: "Blackout"
            // de 1982, a regravacao do Comeblack (2011) e a do MTV Unplugged
            // (2013) tem tempos diferentes. Sem nenhuma no tempo, vale tudo.
            val doArtista = if (duracaoMs != null && duracaoMs > 0) {
                doArtistaTodos.filter { duracaoBate(it.recording, duracaoMs) }.ifEmpty { doArtistaTodos }
            } else doArtistaTodos
            // Titulo marcado como ao vivo ("(MTV Unplugged)"): o ao vivo e o
            // certo, e a regra de rejeitar "live" abaixo e que estava errada
            // para essas faixas — 19 do Unplugged foram para discos de estudio.
            if (marcaAoVivo != null) {
                // Sem filtro de duracao aqui: o video do Unplugged costuma vir
                // cortado (sem a fala antes da musica) e nao bate o tempo.
                val vivos = doArtistaTodos.filter { "live" in secondaryTypes(it.release) }
                if (vivos.isNotEmpty()) {
                    // "Wind of Change" tem 13 ao vivo com o mesmo tempo; o mais
                    // antigo era um de 1993. O disco que leva o nome da marca
                    // ("Unplugged") vence; depois o tempo mais proximo; depois a data.
                    val palavras = MetadataUtils.normalizeForMatch(marcaAoVivo)
                        .split(Regex("""\W+""")).filter { it.length >= 4 && it !in setOf("live", "vivo") }
                    return vivos.sortedWith(
                        compareByDescending<ReleaseChoice> { par ->
                            val nome = MetadataUtils.normalizeForMatch(tituloDoAlbum(par.release))
                            palavras.isNotEmpty() && palavras.all { it in nome }
                        }.thenBy { par ->
                            val dela = par.recording.optLong("length", 0L)
                            if (duracaoMs == null || duracaoMs <= 0 || dela <= 0) Long.MAX_VALUE
                            else kotlin.math.abs(dela - duracaoMs)
                        }.thenBy { it.release.optString("date").ifBlank { "9999" } }
                    ).first()
                }
            }
            val originais = doArtista.filter { par ->
                secondaryTypes(par.release).none { it in TIPOS_REJEITADOS } &&
                    !deVariosArtistas(par.release)
            }
            // Single/broadcast do mesmo ano e mais antigo que a reemissao de
            // estudio — e o original de 1982 esta sem data. Sem preferencia por
            // album, o single virava a tag ("No One Like You / Toccami Toccami"
            // em vez de "Blackout"). Album de estudio vence; sem nenhum, vale
            // qualquer original; sem original, a coletanea ainda e melhor que
            // album vazio.
            val albuns = originais.filter { primaryType(it.release) == "album" }
            // A duracao separa VERSOES (ao vivo, regravacao), nao lancamentos da
            // mesma gravacao. "Is There Anybody There": o video tem 238 s e o
            // Lovedrive 247 s, fora da tolerancia; no tempo so sobravam
            // coletaneas e o single, e a faixa ia para eles. Sem album original
            // nem ao vivo no tempo, vale o album original de tempo mais proximo.
            if (albuns.isEmpty() && duracaoMs != null && duracaoMs > 0 &&
                doArtista.none { "live" in secondaryTypes(it.release) }
            ) {
                val albunsOriginais = doArtistaTodos.filter { par ->
                    primaryType(par.release) == "album" &&
                        secondaryTypes(par.release).none { it in TIPOS_REJEITADOS } &&
                        !deVariosArtistas(par.release)
                }
                if (albunsOriginais.isNotEmpty()) {
                    return albunsOriginais.minWithOrNull(
                        compareBy<ReleaseChoice> { par ->
                            val dela = par.recording.optLong("length", 0L)
                            if (dela <= 0) Long.MAX_VALUE else kotlin.math.abs(dela - duracaoMs)
                        }.thenBy { it.release.optString("date").ifBlank { "9999" } }
                    )
                }
            }
            val candidatos = albuns.ifEmpty { originais }.ifEmpty { doArtista }
            return candidatos.minByOrNull { par ->
                // Data vazia vai para o fim: sem data nao da para provar que e a origem.
                par.release.optString("date").ifBlank { "9999" }
            }
        }

        /**
         * A gravacao tem a duracao do arquivo? Tolerancia de 5 s ou 3% (o que
         * for maior): video do YouTube costuma ter silencio ou vinheta a mais.
         * Gravacao sem duracao no MusicBrainz nao e descartada.
         */
        internal fun duracaoBate(recording: JSONObject, duracaoMs: Long): Boolean {
            val dela = recording.optLong("length", 0L)
            if (dela <= 0L) return true
            val tolerancia = maxOf(5_000L, duracaoMs * 3 / 100)
            return kotlin.math.abs(dela - duracaoMs) <= tolerancia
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
         * O artista buscado e um dos creditados no recording? Sem artista
         * buscado (fallback so por titulo) qualquer um vale — quem chama
         * confere depois. "The " inicial e ignorado: o YouTube e o MusicBrainz
         * divergem em "The Scorpions" / "Scorpions".
         */
        internal fun artistaBate(recording: JSONObject, artist: String): Boolean {
            if (artist.isBlank()) return true
            val creditos = recording.optJSONArray("artist-credit") ?: return true
            val buscado = chaveDeArtista(artist)
            val nomes = (0 until creditos.length()).mapNotNull { i ->
                creditos.optJSONObject(i)?.let { c ->
                    c.optJSONObject("artist")?.optString("name")?.ifBlank { null }
                        ?: c.optString("name")
                }
            }
            return nomes.any { chaveDeArtista(it) == buscado }
        }

        /**
         * O `artist` do credito que corresponde ao artista buscado.
         *
         * [artistaBate] aceita a gravacao se o buscado e QUALQUER creditado,
         * mas a tag recebia sempre o primeiro: "Klaus Meine & Scorpions"
         * mandava a faixa para "Klaus Meine". Sem buscado, fica o primeiro.
         */
        internal fun creditoDoArtista(recording: JSONObject, artist: String): JSONObject? {
            val creditos = recording.optJSONArray("artist-credit") ?: return null
            val artistas = (0 until creditos.length()).mapNotNull { i ->
                creditos.optJSONObject(i)?.optJSONObject("artist")
            }
            if (artist.isNotBlank()) {
                val buscado = chaveDeArtista(artist)
                artistas.firstOrNull { chaveDeArtista(it.optString("name")) == buscado }?.let { return it }
            }
            return artistas.firstOrNull()
        }

        /**
         * Nome do disco, nao da edicao: "Humanity: Hour I" tem edicoes chamadas
         * "Humanity Hour I" e "Humanity - Hour I", e usar o da edicao partia o
         * album em dois na biblioteca (visto no aparelho).
         */
        internal fun tituloDoAlbum(release: JSONObject): String =
            release.optJSONObject("release-group")?.optString("title")?.ifBlank { null }
                ?: release.optString("title")

        private fun chaveDeArtista(nome: String): String = MetadataUtils.chaveDeArtista(nome)

        /** Secondary-types que nunca sao o album de origem da faixa. */
        private val TIPOS_REJEITADOS = setOf("compilation", "live")

        /** MBID fixo do artista especial "Various Artists" no MusicBrainz. */
        private const val VARIOUS_ARTISTS_MBID = "89ad4ac3-39f7-470e-963a-56509c546377"

        /**
         * Coletanea de varios artistas nem sempre tem secondary-type
         * "compilation": "96% Puddel Rock" so se denuncia pelo credito do
         * lancamento, e vencia "Crazy World" em "Wind of Change".
         */
        internal fun deVariosArtistas(release: JSONObject): Boolean {
            val creditos = release.optJSONArray("artist-credit") ?: return false
            return (0 until creditos.length()).any { i ->
                val artista = creditos.optJSONObject(i)?.optJSONObject("artist")
                artista?.optString("id") == VARIOUS_ARTISTS_MBID ||
                    artista?.optString("name").equals("Various Artists", ignoreCase = true)
            }
        }

        internal fun secondaryTypes(release: JSONObject): List<String> {
            val tipos = release.optJSONObject("release-group")
                ?.optJSONArray("secondary-types")
                ?: return emptyList()
            return (0 until tipos.length()).map { tipos.optString(it).lowercase() }
        }

        internal fun primaryType(release: JSONObject): String =
            release.optJSONObject("release-group")
                ?.optString("primary-type")
                ?.lowercase().orEmpty()

        internal fun buildRecordingQuery(title: String, artist: String): String {
            val recording = "recording:\"${escapeLucenePhrase(title.trim())}\""
            val cleanArtist = artist.trim()
            if (cleanArtist.isEmpty()) return recording
            return "$recording AND artist:\"${escapeLucenePhrase(cleanArtist)}\""
        }
    }

    suspend fun searchArtistId(name: String): String? = withContext(io) {
        try {
            delay(REQUEST_DELAY_MS)
            val query = java.net.URLEncoder.encode(name, "UTF-8")
            val url = "$BASE/artist/?query=artist:\"$query\"&fmt=json"
            val json = fetchJson(url) ?: return@withContext null
            val artists = json.optJSONArray("artists") ?: return@withContext null
            if (artists.length() == 0) return@withContext null
            
            // Retorna o MBID do primeiro resultado (melhor correspondência)
            artists.getJSONObject(0).optString("id")
        } catch (e: Exception) {
            null
        }
    }

    suspend fun searchRecording(title: String, artist: String): MusicBrainzRecording? =
        (consultarRecording(title, artist) as? BuscaDeGravacao.Encontrada)?.gravacao

    /**
     * Como [searchRecording], mas separa "nao existe" de "nao respondeu".
     *
     * As duas voltavam nulo, e o reparo da biblioteca nao tinha como saber
     * que o servidor estava fora: seguia faixa por faixa, ~15 s cada, sem
     * conferir nada.
     */
    suspend fun consultarRecording(
        title: String,
        artist: String,
        duracaoMs: Long? = null,
    ): BuscaDeGravacao {
        // "(MTV Unplugged)" sai da busca (o MusicBrainz grava so "Blackout")
        // mas vira preferencia pelo lancamento ao vivo na escolha.
        val aoVivo = MetadataUtils.marcaDeAoVivo(title)
        val semMarca = MetadataUtils.semMarcaDeAoVivo(title)
        val primeira = consultarRecordingUmaVez(semMarca, artist, duracaoMs, aoVivo)
        if (primeira != BuscaDeGravacao.NaoEncontrada) return primeira
        // "The Death Of The Dying" no YouTube e "Death of the Dying" no
        // MusicBrainz (Resurrection Band): a frase Lucene exige o titulo exato.
        val semArtigo = semArtigoInicial(semMarca) ?: return primeira
        return consultarRecordingUmaVez(semArtigo, artist, duracaoMs, aoVivo)
    }

    private suspend fun consultarRecordingUmaVez(
        title: String,
        artist: String,
        duracaoMs: Long?,
        aoVivo: String?,
    ): BuscaDeGravacao = withContext(io) {
        // Sem a marcacao de versao do YouTube na query E no picker: com ela a
        // frase Lucene nao casava e o titulo exato do recording nunca batia.
        val title = MetadataUtils.tituloParaBusca(title)
        return@withContext try {
            delay(1100L) // Rate limit
            val query = buildRecordingQuery(title, artist)
            // limit=100: o padrao (25) devolveu 25 de 141 gravacoes de "Wind of
            // Change" e nenhuma trazia o Crazy World — a coletanea vencia.
            val url = "https://musicbrainz.org/ws/2/recording/?query=${java.net.URLEncoder.encode(query, "UTF-8")}&fmt=json&limit=100&inc=artists+releases+release-groups"

            // Sob rate limit a resposta e um corpo de erro, as vezes com HTTP 200.
            // Desistir na primeira fazia a banda parecer inexistente.
            var recordings: JSONArray? = null
            for (tentativa in 0 until MAX_TENTATIVAS) {
                if (tentativa > 0) delay(BACKOFF_MS * tentativa)
                val resposta = http.get(url)
                when (val resultado = parseSearchResponse(resposta.body, resposta.code)) {
                    is SearchOutcome.Ok -> {
                        recordings = resultado.recordings
                        break
                    }
                    SearchOutcome.Empty -> return@withContext BuscaDeGravacao.NaoEncontrada
                    SearchOutcome.RateLimited -> continue
                }
            }
            val encontrados = recordings ?: return@withContext BuscaDeGravacao.SemResposta

            val escolha = pickOriginalRecording(encontrados, artist, title, duracaoMs, aoVivo)
                ?: return@withContext BuscaDeGravacao.NaoEncontrada
            val item = escolha.recording
            val recordingMbid = item.optString("id")
            val release: JSONObject? = escolha.release
            val releaseMbid = release?.optString("id")
            val releaseGroupId = release?.optJSONObject("release-group")?.optString("id")
            
            val artistObject = item.optJSONArray("artist-credit")?.optJSONObject(0)
            val artistMetadata = creditoDoArtista(item, artist)
            val artistMbid = artistMetadata?.optString("id")

            // Extrair ano do release (first-release-date do release ou date)
            val releaseDate = release?.optString("date") ?: ""
            val year = releaseDate.takeIf { it.length >= 4 }?.substring(0, 4)

            // PASSO 2: Obter número da faixa via endpoint /release (conforme solicitado pelo usuário)
            var trackNumber: String? = null
            var discNumber: String? = null
            
            if (releaseMbid != null) {
                delay(REQUEST_DELAY_MS)
                val releaseUrl = "$BASE/release/$releaseMbid?inc=recordings+media&fmt=json"
                val releaseJson = fetchJsonComRetentativa(releaseUrl)
                val media = releaseJson?.optJSONArray("media")
                if (media != null) {
                    outer@for (m in 0 until media.length()) {
                        val medium = media.getJSONObject(m)
                        val tracks = medium.optJSONArray("tracks") ?: continue
                        for (t in 0 until tracks.length()) {
                            val track = tracks.getJSONObject(t)
                            if (track.optJSONObject("recording")?.optString("id") == recordingMbid) {
                                trackNumber = track.optString("number")
                                discNumber = medium.optInt("position", 1).toString().takeIf { it != "1" }
                                break@outer
                            }
                        }
                    }
                }
            }

            BuscaDeGravacao.Encontrada(
                MusicBrainzRecording(
                    title = item.optString("title"),
                    artist = artistMetadata?.optString("name") ?: artistObject?.optString("name") ?: artist,
                    album = release?.let { tituloDoAlbum(it) } ?: "",
                    releaseId = releaseMbid,
                    releaseGroupId = releaseGroupId,
                    artistId = artistMbid,
                    year = year,
                    trackNumber = trackNumber,
                    discNumber = discNumber
                )
            )
        } catch (e: Exception) {
            // Rede caiu ou resposta ilegivel: nao da para dizer que a faixa
            // nao existe.
            LocalLogger.debug("MusicBrainz sem resposta: ${e.message}", tag = "MusicBrainz")
            BuscaDeGravacao.SemResposta
        }
    }

    /**
     * Opcoes de album para a correcao de uma faixa (ver [candidatosDeAlbum]).
     * `null` quando o MusicBrainz nao respondeu — diferente de "nao achou",
     * que e lista vazia: a tela pede nova tentativa em vez de desistir.
     */
    suspend fun buscarCandidatos(title: String, artist: String): List<CandidatoDeAlbum>? {
        val primeira = buscarCandidatosUmaVez(title, artist)
        if (primeira == null || primeira.isNotEmpty()) return primeira
        val semArtigo = semArtigoInicial(MetadataUtils.tituloParaBusca(title)) ?: return primeira
        return buscarCandidatosUmaVez(semArtigo, artist)
    }

    private suspend fun buscarCandidatosUmaVez(title: String, artist: String): List<CandidatoDeAlbum>? = withContext(io) {
        val titulo = MetadataUtils.tituloParaBusca(title)
        val query = buildRecordingQuery(titulo, artist)
        val url = "$BASE/recording/?query=${java.net.URLEncoder.encode(query, "UTF-8")}" +
            "&fmt=json&limit=100&inc=artists+releases+release-groups"
        for (tentativa in 0 until MAX_TENTATIVAS) {
            delay(if (tentativa == 0) REQUEST_DELAY_MS else BACKOFF_MS * tentativa)
            val resposta = runCatching { http.get(url) }.getOrNull() ?: continue
            when (val resultado = parseSearchResponse(resposta.body, resposta.code)) {
                is SearchOutcome.Ok -> return@withContext candidatosDeAlbum(resultado.recordings, artist, titulo)
                SearchOutcome.Empty -> return@withContext emptyList()
                SearchOutcome.RateLimited -> continue
            }
        }
        null
    }

    /** O candidato escolhido como [MusicBrainzRecording], com faixa e disco do lancamento. */
    suspend fun gravacaoDoCandidato(candidato: CandidatoDeAlbum): MusicBrainzRecording = withContext(io) {
        delay(REQUEST_DELAY_MS)
        val media = fetchJsonComRetentativa("$BASE/release/${candidato.releaseId}?inc=recordings+media&fmt=json")
            ?.optJSONArray("media")
        var faixa: String? = null
        var disco: String? = null
        if (media != null) {
            achou@ for (m in 0 until media.length()) {
                val medium = media.optJSONObject(m) ?: continue
                val tracks = medium.optJSONArray("tracks") ?: continue
                for (t in 0 until tracks.length()) {
                    val track = tracks.optJSONObject(t) ?: continue
                    if (track.optJSONObject("recording")?.optString("id") == candidato.recordingId) {
                        faixa = track.optString("number")
                        disco = medium.optInt("position", 1).toString().takeIf { it != "1" }
                        break@achou
                    }
                }
            }
        }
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

    suspend fun getArtistDetails(mbid: String): MBBandDetails? = withContext(io) {
        val json = lookupArtist(mbid, inc = "tags,genres,aliases,url-rels") ?: return@withContext null
        parseArtistDetails(json)
    }

    /**
     * Obtém as tags de um artista usando seu MBID.
     * @param mbid MusicBrainz ID do artista
     * @return Lista de tags do artista
     */
    suspend fun getArtistTags(mbid: String): List<String> = withContext(io) {
        val details = getArtistDetails(mbid)
        details?.tags ?: emptyList()
    }

    /**
     * Obtém as tags de um artista pelo nome.
     * Primeiro busca o MBID pelo nome, depois busca as tags.
     * @param artistName Nome do artista
     * @return Lista de tags do artista
     */
    suspend fun getArtistTagsByName(artistName: String): List<String> = withContext(io) {
        try {
            val mbid = searchArtistId(artistName) ?: return@withContext emptyList()
            getArtistTags(mbid)
        } catch (e: Exception) {
            emptyList()
        }
    }

    // =====================================================
    // AREAS - Países e regiões
    // =====================================================

// =====================================================
    // PRIVATE HELPERS - Métodos auxiliares
    // =====================================================
    
    private suspend fun lookupArtist(mbid: String, inc: String): JSONObject? {
        delay(REQUEST_DELAY_MS)
        return fetchJson("$BASE/artist/$mbid?inc=$inc&fmt=json")
    }

    /**
     * [fetchJson] com as mesmas retentativas da busca. O lookup do release
     * (numero da faixa) desistia no primeiro 503 e a faixa ficava com album
     * certo e sem numero — com o MusicBrainz recusando 10 de 14 pedidos
     * (medido em 14/12), era o caso comum.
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

    private suspend fun fetchJson(urlString: String): JSONObject? {
        val resposta = http.get(urlString)
        if (resposta.code != 200) return null
        val body = resposta.body ?: return null
        return runCatching { JSONObject(body) }.getOrNull()
    }

    private fun parseArtistDetails(json: JSONObject): MBBandDetails {
        val tags = mutableListOf<String>()
        val tagsArray = json.optJSONArray("tags")
        if (tagsArray != null) {
            for (i in 0 until tagsArray.length()) {
                tags.add(tagsArray.getJSONObject(i).optString("name"))
            }
        }
        
        val genres = mutableListOf<String>()
        val genresArray = json.optJSONArray("genres")
        if (genresArray != null) {
            for (i in 0 until genresArray.length()) {
                genres.add(genresArray.getJSONObject(i).optString("name"))
            }
        }
        
        return MBBandDetails(
            id = json.optString("id"),
            name = json.optString("name"),
            sortName = json.optString("sort-name", ""),
            country = json.optString("country", ""),
            type = json.optString("type", ""),
            beginArea = json.optJSONObject("begin-area")?.optString("name"),
            disambiguation = json.optString("disambiguation", ""),
            tags = tags,
            genres = genres,
            aliases = json.optJSONArray("aliases")?.let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it).optString("name") }
            } ?: emptyList(),
            urls = parseUrls(json)
        )
    }

    private fun parseUrls(artist: JSONObject): List<MBUrl> {
        val urls = mutableListOf<MBUrl>()
        val relations = artist.optJSONArray("relations") ?: return urls
        
        for (i in 0 until relations.length()) {
            val rel = relations.getJSONObject(i)
            val urlType = rel.optString("type")
            if (urlType == "official homepage" || urlType == "wikipedia" || 
                urlType == "discogs" || urlType == "allmusic" || urlType == "last.fm") {
                val target = rel.optJSONObject("target")
                if (target != null) {
                    urls.add(MBUrl(
                        type = urlType,
                        url = target.optString("resource")
                    ))
                }
            }
        }
        
        return urls
    }

}

// =====================================================
// DATA MODELS - Modelos de dados
// =====================================================

/**
 * Desfecho de uma busca de gravacao no MusicBrainz.
 *
 * [SemResposta] (503 esgotado, rede fora) nao e [NaoEncontrada]: so a
 * segunda diz algo sobre a faixa.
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

/**
 * Detalhes completos do artista/banda
 */
data class MBBandDetails(
    val id: String,
    val name: String,
    val sortName: String,
    val country: String,
    val type: String,
    val beginArea: String?,
    val disambiguation: String,
    val tags: List<String>,
    val genres: List<String>,
    val aliases: List<String>,
    val urls: List<MBUrl>
)

/**
 * URL relacionada ao artista
 */
data class MBUrl(
    val type: String,
    val url: String
)

// Modelos existentes mantidos para compatibilidade
