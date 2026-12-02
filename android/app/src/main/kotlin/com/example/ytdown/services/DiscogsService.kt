package com.example.ytdown.services

import com.example.ytdown.BuildConfig
import com.example.ytdown.core.metadata.model.MusicBrainzRecording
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
) : FonteDeGravacao {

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
        val parametros = listOf("artist" to artist, "track" to title, "type" to "master", "per_page" to "50")
            .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val resposta = http.get("$BASE/database/search?$parametros")
        // 429 (limite de 60/min) e queda de rede nao sao "nao existe".
        if (resposta.code !in 200..299) return BuscaDeGravacao.SemResposta
        val masters = runCatching { JSONObject(resposta.body.orEmpty()).optJSONArray("results") }.getOrNull()
            ?: return BuscaDeGravacao.SemResposta
        val escolha = SeletorDoDiscogs.escolher(masters, artist) ?: return BuscaDeGravacao.NaoEncontrada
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

    private companion object {
        const val BASE = "https://api.discogs.com"
    }
}
