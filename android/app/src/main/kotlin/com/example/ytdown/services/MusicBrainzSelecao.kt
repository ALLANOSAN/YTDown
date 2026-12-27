package com.example.ytdown.services

import com.example.ytdown.services.MusicBrainzService.ReleaseChoice
import com.example.ytdown.services.MusicBrainzService.SearchOutcome
import com.example.ytdown.utils.MetadataUtils
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * Logica pura do MusicBrainz: montagem de query, leitura da resposta JSON e escolha da
 * gravacao/lancamento de origem. Sem rede — os helpers ficam como extensoes do companion
 * de [MusicBrainzService] para preservar a API `MusicBrainzService.funcao(...)`.
 */

/** Secondary-types que nunca sao o album de origem da faixa. */
private val TIPOS_REJEITADOS = setOf("compilation", "live")

/** MBID fixo do artista especial "Various Artists" no MusicBrainz. */
private const val VARIOUS_ARTISTS_MBID = "89ad4ac3-39f7-470e-963a-56509c546377"

/**
 * O titulo sem "The " no comeco, ou null se nao comeca assim. So o artigo
 * ingles: "O"/"A" fazem parte do nome com mais frequencia ("O Segredo").
 */
internal fun MusicBrainzService.Companion.semArtigoInicial(title: String): String? =
    MetadataUtils.tituloParaBusca(title).trim()
        .takeIf { it.startsWith("the ", ignoreCase = true) }
        ?.substring(4)?.trim()?.ifBlank { null }

private fun escapeLucenePhrase(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")

/**
 * Le a resposta de busca distinguindo estrangulamento de ausencia real. O rate limit
 * vem como `{"error": "...busy..."}`, as vezes com HTTP 200; colapsar isso em "sem
 * resultado" fazia a banda parecer inexistente de forma intermitente.
 */
internal fun MusicBrainzService.Companion.parseSearchResponse(body: String?, httpCode: Int): SearchOutcome {
    val json = body?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
    if (json?.has("error") == true || httpCode !in 200..299) return SearchOutcome.RateLimited
    val recordings = json?.optJSONArray("recordings")
    return if (recordings == null || recordings.length() == 0) SearchOutcome.Empty else SearchOutcome.Ok(recordings)
}

/** Todos os pares (recording, release) das gravacoes que passam em [aceita]. */
private fun pares(recordings: JSONArray, aceita: (JSONObject) -> Boolean): List<ReleaseChoice> =
    MusicBrainzService.objetos(recordings).filter(aceita).flatMap { recording ->
        MusicBrainzService.objetos(recording.optJSONArray("releases")).map { ReleaseChoice(recording, it) }
    }

internal fun MusicBrainzService.Companion.objetos(array: JSONArray?): List<JSONObject> =
    if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optJSONObject(it) }

/** Distancia entre a duracao da gravacao e a do arquivo; sem uma das duas, vai para o fim. */
private fun distanciaDeTempo(par: ReleaseChoice, duracaoMs: Long?): Long {
    val dela = par.recording.optLong("length", 0L)
    return if (duracaoMs == null || duracaoMs <= 0 || dela <= 0) Long.MAX_VALUE else abs(dela - duracaoMs)
}

/** Data vazia vai para o fim: sem data nao da para provar que e a origem. */
internal fun MusicBrainzService.Companion.data(par: ReleaseChoice): String =
    par.release.optString("date").ifBlank { "9999" }

private fun ehOriginal(release: JSONObject): Boolean =
    MusicBrainzService.secondaryTypes(release).none { it in TIPOS_REJEITADOS } &&
        !MusicBrainzService.deVariosArtistas(release)

/**
 * Escolhe de qual gravacao/lancamento a faixa saiu originalmente: percorre todos os
 * pares (recording, release), descarta coletanea/ao vivo e fica com o mais antigo.
 * Pegar `recordings[0]` gravava "The Very Best Of Whitecross" como album.
 * So valem recordings com o titulo buscado: titulo generico casava outra musica
 * ("Baby Back Now" numa busca por "Now!" dos Scorpions).
 */
internal fun MusicBrainzService.Companion.pickOriginalRecording(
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
        .ifEmpty { pares(recordings) { MusicBrainzService.tituloComSufixoDeVersao(it.optString("title"), title) } }
    // `artist:"Queen"` e frase Lucene e casa "Queen Latifah": sem conferir o credito,
    // a gravacao de OUTRO artista vencia. Nenhum do artista buscado: nao ha match.
    val doArtistaTodos = pares.filter { MusicBrainzService.artistaBate(it.recording, artist) }
    if (doArtistaTodos.isEmpty()) return null
    val duracao = duracaoMs?.takeIf { it > 0 }
    // A duracao separa versoes de mesmo titulo ("Blackout" de 1982, Comeblack, Unplugged).
    val doArtista = duracao
        ?.let { d -> doArtistaTodos.filter { MusicBrainzService.duracaoBate(it.recording, d) }.ifEmpty { doArtistaTodos } }
        ?: doArtistaTodos
    // Titulo marcado como ao vivo: o ao vivo e o certo (19 do Unplugged iam para estudio).
    // Sem filtro de duracao: o video do Unplugged costuma vir cortado.
    if (marcaAoVivo != null) {
        val vivos = doArtistaTodos.filter { "live" in MusicBrainzService.secondaryTypes(it.release) }
        if (vivos.isNotEmpty()) {
            // "Wind of Change" tem 13 ao vivo com o mesmo tempo: o disco com o nome da
            // marca ("Unplugged") vence; depois o tempo mais proximo; depois a data.
            val palavras = MetadataUtils.normalizeForMatch(marcaAoVivo)
                .split(Regex("""\W+""")).filter { it.length >= 4 && it !in setOf("live", "vivo") }
            return vivos.sortedWith(
                compareByDescending<ReleaseChoice> { par ->
                    val nome = MetadataUtils.normalizeForMatch(MusicBrainzService.tituloDoAlbum(par.release))
                    palavras.isNotEmpty() && palavras.all { it in nome }
                }.thenBy { distanciaDeTempo(it, duracaoMs) }.thenBy { MusicBrainzService.data(it) },
            ).first()
        }
    }
    val originais = doArtista.filter { ehOriginal(it.release) }
    // Single do mesmo ano e mais antigo que a reemissao de estudio (e o original esta
    // sem data): album de estudio vence; sem ele, qualquer original; senao a coletanea.
    val albuns = originais.filter { MusicBrainzService.primaryType(it.release) == "album" }
    // A duracao separa VERSOES, nao lancamentos da mesma gravacao: "Is There Anybody There"
    // tem 238 s no video e 247 s no Lovedrive. Sem album nem ao vivo no tempo, vale o
    // album original de tempo mais proximo.
    if (albuns.isEmpty() && duracao != null && doArtista.none { "live" in MusicBrainzService.secondaryTypes(it.release) }) {
        doArtistaTodos
            .filter { MusicBrainzService.primaryType(it.release) == "album" && ehOriginal(it.release) }
            .minWithOrNull(compareBy<ReleaseChoice> { distanciaDeTempo(it, duracaoMs) }.thenBy { MusicBrainzService.data(it) })
            ?.let { return it }
    }
    return albuns.ifEmpty { originais }.ifEmpty { doArtista }
        .minByOrNull { MusicBrainzService.data(it) }
}

/**
 * A gravacao tem a duracao do arquivo? Tolerancia de 5 s ou 3% (o maior): o video
 * costuma ter silencio ou vinheta a mais. Gravacao sem duracao nao e descartada.
 */
internal fun MusicBrainzService.Companion.duracaoBate(recording: JSONObject, duracaoMs: Long): Boolean {
    val dela = recording.optLong("length", 0L)
    return dela <= 0L || abs(dela - duracaoMs) <= maxOf(5_000L, duracaoMs * 3 / 100)
}

/** "Love of My Life (stereo)" / "[Remastered]" / " - Live" ainda sao "Love of My Life". */
internal fun MusicBrainzService.Companion.tituloComSufixoDeVersao(encontrado: String, buscado: String): Boolean {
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
internal fun MusicBrainzService.Companion.artistaBate(recording: JSONObject, artist: String): Boolean {
    if (artist.isBlank()) return true
    val creditos = recording.optJSONArray("artist-credit") ?: return true
    val buscado = MetadataUtils.chaveDeArtista(artist)
    return MusicBrainzService.objetos(creditos).any { c ->
        val nome = c.optJSONObject("artist")?.optString("name")?.ifBlank { null } ?: c.optString("name")
        MetadataUtils.chaveDeArtista(nome) == buscado
    }
}

/**
 * O `artist` do credito que corresponde ao buscado; sem buscado, o primeiro.
 * A tag recebia sempre o primeiro: "Klaus Meine & Scorpions" ia para "Klaus Meine".
 */
internal fun MusicBrainzService.Companion.creditoDoArtista(recording: JSONObject, artist: String): JSONObject? {
    val artistas = MusicBrainzService.objetos(recording.optJSONArray("artist-credit") ?: return null)
        .mapNotNull { it.optJSONObject("artist") }
    val buscado = MetadataUtils.chaveDeArtista(artist)
    return artistas.firstOrNull { artist.isNotBlank() && MetadataUtils.chaveDeArtista(it.optString("name")) == buscado }
        ?: artistas.firstOrNull()
}

/** Nome do disco, nao da edicao: "Humanity Hour I" e "Humanity - Hour I" partiam o album em dois. */
internal fun MusicBrainzService.Companion.tituloDoAlbum(release: JSONObject): String =
    release.optJSONObject("release-group")?.optString("title")?.ifBlank { null }
        ?: release.optString("title")

/** Coletanea de varios artistas nem sempre tem o tipo "compilation" ("96% Puddel Rock"). */
internal fun MusicBrainzService.Companion.deVariosArtistas(release: JSONObject): Boolean =
    MusicBrainzService.objetos(release.optJSONArray("artist-credit")).any { credito ->
        val artista = credito.optJSONObject("artist")
        artista?.optString("id") == VARIOUS_ARTISTS_MBID ||
            artista?.optString("name").equals("Various Artists", ignoreCase = true)
    }

internal fun MusicBrainzService.Companion.secondaryTypes(release: JSONObject): List<String> {
    val tipos = release.optJSONObject("release-group")?.optJSONArray("secondary-types") ?: return emptyList()
    return (0 until tipos.length()).map { tipos.optString(it).lowercase() }
}

internal fun MusicBrainzService.Companion.primaryType(release: JSONObject): String =
    release.optJSONObject("release-group")?.optString("primary-type")?.lowercase().orEmpty()

/** Query Lucene de recording. Sem artista a clausula sai: `artist:""` depende do servidor. */
internal fun MusicBrainzService.Companion.buildRecordingQuery(title: String, artist: String): String {
    val recording = "recording:\"${escapeLucenePhrase(title.trim())}\""
    return if (artist.isBlank()) recording else "$recording AND artist:\"${escapeLucenePhrase(artist.trim())}\""
}
