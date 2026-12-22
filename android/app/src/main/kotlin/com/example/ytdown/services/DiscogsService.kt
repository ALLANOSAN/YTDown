package com.example.ytdown.services

import com.example.ytdown.BuildConfig
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plano B do MusicBrainz para descobrir o album de origem de uma faixa.
 *
 * Testado contra a API real antes de entrar: acertou 9 de 10 faixas da
 * biblioteca, inclusive "On the Rock" do Leviticus (o MusicBrainz nao tem) e
 * "Capitulo 4 Versiculo 3" (o MusicBrainz dava coletanea). Nao traz numero
 * de faixa nem IDs de capa — por isso e plano B, nao fonte principal.
 *
 * Autentica com chave e segredo do consumidor (`.secrets.json`), o que a
 * busca do Discogs aceita sem o fluxo OAuth completo.
 */
@Singleton
class DiscogsService internal constructor(
    private val http: MusicBrainzHttpClient,
    private val chaveConfigurada: Boolean,
) : FonteDeGravacao, com.example.ytdown.core.business.NomesDoArtista {

    @Inject
    constructor() : this(
        OkHttpMusicBrainzClient(
            userAgent = "YTDown/1.0.0",
            cabecalhos = mapOf(
                "Authorization" to
                    "Discogs key=${BuildConfig.DISCOGS_CONSUMER_KEY}, secret=${BuildConfig.DISCOGS_CONSUMER_SECRET}",
            ),
        ),
        BuildConfig.DISCOGS_CONSUMER_KEY.isNotBlank(),
    )

    override suspend fun consultar(title: String, artist: String): BuscaDeGravacao {
        // Sem chave no build o plano B fica desligado, sem chamar a rede.
        if (!chaveConfigurada || title.isBlank() || artist.isBlank()) return BuscaDeGravacao.NaoEncontrada
        val albuns = albuns(title, artist) ?: return BuscaDeGravacao.SemResposta
        val escolha = albuns.firstOrNull() ?: return BuscaDeGravacao.NaoEncontrada
        return BuscaDeGravacao.Encontrada(
            MusicBrainzRecording(
                title = title,
                artist = escolha.artista,
                album = escolha.album,
                releaseId = null,
                artistId = null,
                year = escolha.ano,
            )
        )
    }

    /**
     * Albuns de origem da faixa segundo o Discogs, do mais antigo ao mais novo.
     * Vazio = o Discogs nao tem; null = nao respondeu (429, rede). Sem chave
     * no build devolve vazio sem chamar a rede.
     *
     * Master primeiro (agrupa as edicoes); sem master, os releases soltos.
     * Disco sem master no Discogs ("O Segredo", Fruto Sagrado, 2001) nao
     * aparece na busca por master: a faixa caia como nao encontrada e o
     * album ficava "YTDown". Testado contra a API real em 14/12.
     */
    suspend fun albuns(title: String, artist: String): List<AlbumDoDiscogs>? {
        if (!chaveConfigurada || title.isBlank() || artist.isBlank()) return emptyList()
        for (tipo in listOf("master", "release")) {
            // 60 pedidos/min com chave: agora o Discogs tambem cobre as recusas
            // do MusicBrainz e e chamado muito mais vezes por reparo.
            delay(INTERVALO_MS)
            val parametros = listOf("artist" to artist, "track" to title, "type" to tipo, "per_page" to "50")
                .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
            val resposta = runCatching { http.get("$BASE/database/search?$parametros") }.getOrNull()
                ?: return null
            // 429 (limite de 60/min) e queda de rede nao sao "nao existe".
            if (resposta.code !in 200..299) return null
            val resultados = runCatching { JSONObject(resposta.body.orEmpty()).optJSONArray("results") }.getOrNull()
                ?: return null
            val achados = SeletorDoDiscogs.todos(resultados, artist)
            if (achados.isNotEmpty()) return achados
        }
        return emptyList()
    }

    private val variacoes = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    /**
     * Outros nomes do artista no Discogs ("namevariations"): a Resurrection
     * Band aparece no YouTube como "Rez Band - The Main Event". Serve para
     * limpar esse prefixo do titulo. Guardado por artista (2 pedidos por
     * banda); falha de rede devolve vazio e nao fica guardada.
     */
    override suspend fun outrosNomes(artista: String): List<String> {
        if (!chaveConfigurada || artista.isBlank()) return emptyList()
        val chave = com.example.ytdown.utils.MetadataUtils.chaveDeArtista(artista)
        variacoes[chave]?.let { return it }

        delay(INTERVALO_MS)
        val busca = runCatching {
            http.get("$BASE/database/search?type=artist&q=${URLEncoder.encode(artista, "UTF-8")}")
        }.getOrNull()?.takeIf { it.code in 200..299 } ?: return emptyList()
        val resultados = runCatching { JSONObject(busca.body.orEmpty()).optJSONArray("results") }.getOrNull()
            ?: return emptyList()
        // So o artista de mesmo nome: a busca textual traz "Resurrection (2)".
        val id = (0 until resultados.length()).map { resultados.getJSONObject(it) }
            .firstOrNull { com.example.ytdown.utils.MetadataUtils.chaveDeArtista(it.optString("title")) == chave }
            ?.optLong("id")
        if (id == null) {
            variacoes[chave] = emptyList()
            return emptyList()
        }

        delay(INTERVALO_MS)
        val pagina = runCatching { http.get("$BASE/artists/$id") }.getOrNull()
            ?.takeIf { it.code in 200..299 } ?: return emptyList()
        val nomes = runCatching { JSONObject(pagina.body.orEmpty()).optJSONArray("namevariations") }.getOrNull()
            ?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }
            .orEmpty()
        variacoes[chave] = nomes
        return nomes
    }

    private companion object {
        const val BASE = "https://api.discogs.com"
        const val INTERVALO_MS = 1100L
    }
}
