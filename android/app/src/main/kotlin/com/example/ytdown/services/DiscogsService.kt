package com.example.ytdown.services

import com.example.ytdown.BuildConfig
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
import com.example.ytdown.utils.MetadataUtils
import kotlinx.coroutines.delay
import org.json.JSONArray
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

    override fun podeConsultar(title: String, artist: String) =
        chaveConfigurada && title.isNotBlank() && artist.isNotBlank()

    override suspend fun consultar(title: String, artist: String): BuscaDeGravacao {
        // Sem chave no build o plano B fica desligado, sem chamar a rede.
        if (!chaveConfigurada || title.isBlank() || artist.isBlank()) return BuscaDeGravacao.NaoEncontrada
        // Mesma regra do MusicBrainz: "(Ao Vivo)" sai da busca e vira preferencia na escolha.
        val marca = MetadataUtils.marcaDeAoVivo(title)
        val opcoes = opcoes(MetadataUtils.semMarcaDeAoVivo(title), artist)
            ?: return BuscaDeGravacao.SemResposta
        val aoVivo = opcoes.filter { it.tipo == TipoDeLancamento.AO_VIVO }
        val preferido = marca?.let { m ->
            aoVivo.firstOrNull { it.album.contains(m, ignoreCase = true) } ?: aoVivo.firstOrNull()
        }
        val escolha = preferido
            ?: opcoes.firstOrNull { it.tipo == TipoDeLancamento.ALBUM }
            ?: return BuscaDeGravacao.NaoEncontrada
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
     * Todos os discos com a faixa. Consulta masters E releases soltos: parando
     * nos masters, "Indiferenca" (Oficina G3, so release) sumia sempre que
     * outro disco da faixa tinha master. Vazio = o Discogs nao tem; null = nao
     * respondeu (429, rede). Sem chave no build devolve vazio sem chamar a rede.
     */
    suspend fun opcoes(title: String, artist: String): List<AlbumDoDiscogs>? {
        if (!chaveConfigurada || title.isBlank() || artist.isBlank()) return emptyList()
        val juntos = JSONArray()
        var falhou = false
        for (tipo in listOf("master", "release")) {
            // 60 pedidos/min com chave: agora o Discogs tambem cobre as recusas
            // do MusicBrainz e e chamado muito mais vezes por reparo.
            delay(INTERVALO_MS)
            val parametros = listOf("artist" to artist, "track" to title, "type" to tipo, "per_page" to "50")
                .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
            val resultados = buscarJson("$BASE/database/search?$parametros")?.optJSONArray("results")
            if (resultados == null) {
                falhou = true
                continue
            }
            for (i in 0 until resultados.length()) juntos.put(resultados.get(i))
        }
        val achados = SeletorDoDiscogs.opcoes(juntos, artist)
        // 429 (limite de 60/min) e queda de rede nao sao "nao existe".
        return if (achados.isEmpty() && falhou) null else achados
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
        val chave = MetadataUtils.chaveDeArtista(artista)
        variacoes[chave]?.let { return it }

        delay(INTERVALO_MS)
        val resultados = buscarJson("$BASE/database/search?type=artist&q=${URLEncoder.encode(artista, "UTF-8")}")
            ?.optJSONArray("results") ?: return emptyList()
        // So o artista de mesmo nome: a busca textual traz "Resurrection (2)".
        val id = (0 until resultados.length()).map { resultados.getJSONObject(it) }
            .firstOrNull { MetadataUtils.chaveDeArtista(it.optString("title")) == chave }
            ?.optLong("id")
            ?: return emptyList<String>().also { variacoes[chave] = it }

        delay(INTERVALO_MS)
        val pagina = buscarJson("$BASE/artists/$id") ?: return emptyList()
        return pagina.optJSONArray("namevariations")
            ?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }
            .orEmpty()
            .also { variacoes[chave] = it }
    }

    /** O corpo JSON de uma resposta 2xx; null em erro HTTP, queda de rede ou corpo ilegivel. */
    private suspend fun buscarJson(url: String): JSONObject? =
        runCatching { http.get(url) }.getOrNull()
            ?.takeIf { it.code in 200..299 }
            ?.let { runCatching { JSONObject(it.body.orEmpty()) }.getOrNull() }

    private companion object {
        const val BASE = "https://api.discogs.com"
        const val INTERVALO_MS = 1100L
    }
}
