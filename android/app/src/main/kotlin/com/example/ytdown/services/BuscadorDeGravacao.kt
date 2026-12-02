package com.example.ytdown.services

import javax.inject.Inject
import javax.inject.Singleton

/** Uma fonte que responde "de que gravacao/album e esta faixa?". */
fun interface FonteDeGravacao {
    suspend fun consultar(title: String, artist: String): BuscaDeGravacao
}

/**
 * MusicBrainz primeiro; o Discogs so quando o MusicBrainz responde que nao
 * tem a faixa. Silencio do MusicBrainz continua silencio: e o disjuntor do
 * reparo que decide parar, e mascara-lo trocaria a fonte de metade da
 * biblioteca durante uma queda.
 */
@Singleton
class BuscadorDeGravacao internal constructor(
    private val principal: FonteDeGravacao,
    private val planoB: FonteDeGravacao,
) {
    @Inject
    constructor(musicBrainz: MusicBrainzService, discogs: DiscogsService) :
        this(FonteDeGravacao(musicBrainz::consultarRecording), discogs)

    suspend fun consultar(title: String, artist: String): BuscaDeGravacao =
        when (val busca = principal.consultar(title, artist)) {
            BuscaDeGravacao.NaoEncontrada -> planoB.consultar(title, artist)
            else -> busca
        }
}
