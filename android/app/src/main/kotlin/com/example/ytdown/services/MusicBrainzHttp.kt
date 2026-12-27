package com.example.ytdown.services

import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.URLEncoder

private const val BASE = "https://musicbrainz.org/ws/2"

// 5 tentativas com espera crescente (~15 s no total): o 503 do
// MusicBrainz dura minutos, e 3 em ~4,5 s deixavam o reparo sem fonte.
private const val MAX_TENTATIVAS = 5
private const val BACKOFF_MS = 1500L

/** Intervalo minimo entre pedidos ao MusicBrainz (rate limit de 1 por segundo). */
internal const val REQUEST_DELAY_MS = 1100L

/**
 * Camada HTTP das buscas do MusicBrainz: URL de busca, retentativas de rate limit (o
 * corpo de erro as vezes vem com HTTP 200) e lookup de release com as mesmas retentativas.
 */
internal class HttpDoMusicBrainz(private val http: MusicBrainzHttpClient) {

    // limit=100: o padrao (25) devolveu 25 de 141 gravacoes de "Wind of Change" e nenhuma
    // trazia o Crazy World, entao a coletanea vencia.
    fun urlDeBusca(title: String, artist: String): String =
        "$BASE/recording/?query=${URLEncoder.encode(MusicBrainzService.buildRecordingQuery(title, artist), "UTF-8")}" +
            "&fmt=json&limit=100&inc=artists+releases+release-groups"

    /** URL do release com as gravacoes e meios para descobrir faixa e disco. */
    fun urlDoRelease(releaseId: String): String =
        "$BASE/release/$releaseId?inc=recordings+media&fmt=json"

    /**
     * Busca de recording com retentativa: sob rate limit a resposta e um corpo de erro,
     * as vezes com HTTP 200, e desistir na primeira fazia a banda parecer inexistente.
     * Devolve [MusicBrainzService.SearchOutcome.RateLimited] quando as tentativas acabam.
     */
    suspend fun buscarComRetentativa(url: String): MusicBrainzService.SearchOutcome {
        repeat(MAX_TENTATIVAS) { tentativa ->
            delay(if (tentativa == 0) REQUEST_DELAY_MS else BACKOFF_MS * tentativa)
            // Rede caiu (excecao): sem resposta ja, como antes da refatoracao. Repetir 5x
            // levava ~16 s por faixa e o disjuntor so abria depois de ~50 s.
            val resposta = runCatching { http.get(url) }.getOrNull()
                ?: return MusicBrainzService.SearchOutcome.RateLimited
            val resultado = MusicBrainzService.parseSearchResponse(resposta.body, resposta.code)
            if (resultado != MusicBrainzService.SearchOutcome.RateLimited) return resultado
        }
        return MusicBrainzService.SearchOutcome.RateLimited
    }

    /**
     * GET com as mesmas retentativas da busca. O lookup do release desistia no primeiro 503
     * e a faixa ficava sem numero: com 10 de 14 pedidos recusados (14/12), era o caso comum.
     */
    suspend fun fetchJsonComRetentativa(urlString: String): JSONObject? {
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
