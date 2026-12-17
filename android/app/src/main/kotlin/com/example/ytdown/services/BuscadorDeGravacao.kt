package com.example.ytdown.services

import javax.inject.Inject
import javax.inject.Singleton

/** Uma fonte que responde "de que gravacao/album e esta faixa?". */
fun interface FonteDeGravacao {
    suspend fun consultar(title: String, artist: String): BuscaDeGravacao

    /** Com a duracao do arquivo, para separar versoes de mesmo titulo. */
    suspend fun consultar(title: String, artist: String, duracaoMs: Long?): BuscaDeGravacao =
        consultar(title, artist)
}

/**
 * MusicBrainz primeiro; o Discogs quando o MusicBrainz nao tem a faixa OU
 * recusa responder (503/rate limit). Antes a recusa so virava silencio, e a
 * faixa ficava sem conferir mesmo existindo no Discogs. A recusa sai no log e
 * a [BuscaDeGravacao.Encontrada] vem marcada, para o reparo contar e avisar.
 * Se o Discogs tambem nao achar, continua [BuscaDeGravacao.SemResposta]: o
 * MusicBrainz nao disse que a faixa nao existe, e o disjuntor segue valendo.
 */
@Singleton
class BuscadorDeGravacao internal constructor(
    private val principal: FonteDeGravacao,
    private val planoB: FonteDeGravacao,
) {
    @Inject
    constructor(musicBrainz: MusicBrainzService, discogs: DiscogsService) :
        this(
            object : FonteDeGravacao {
                override suspend fun consultar(title: String, artist: String) =
                    musicBrainz.consultarRecording(title, artist)
                override suspend fun consultar(title: String, artist: String, duracaoMs: Long?) =
                    musicBrainz.consultarRecording(title, artist, duracaoMs)
            },
            discogs,
        )

    suspend fun consultar(title: String, artist: String, duracaoMs: Long? = null): BuscaDeGravacao =
        when (val busca = principal.consultar(title, artist, duracaoMs)) {
            BuscaDeGravacao.NaoEncontrada -> planoB.consultar(title, artist)
            BuscaDeGravacao.SemResposta -> {
                com.example.ytdown.utils.LocalLogger.warning(
                    "MusicBrainz recusou \"$artist - $title\"; tentando o Discogs",
                    tag = "BuscadorDeGravacao",
                )
                when (val doDiscogs = planoB.consultar(title, artist)) {
                    is BuscaDeGravacao.Encontrada -> doDiscogs.copy(recusadoPeloMusicBrainz = true)
                    else -> BuscaDeGravacao.SemResposta
                }
            }
            is BuscaDeGravacao.Encontrada -> busca
        }
}
