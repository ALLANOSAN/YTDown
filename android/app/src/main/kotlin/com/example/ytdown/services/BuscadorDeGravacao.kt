package com.example.ytdown.services

import javax.inject.Inject
import javax.inject.Singleton

/** Uma fonte que responde "de que gravacao/album e esta faixa?". */
fun interface FonteDeGravacao {
    /** Falso quando a fonte nem chega a perguntar (sem chave, sem artista). */
    fun podeConsultar(title: String, artist: String): Boolean = true

    suspend fun consultar(title: String, artist: String): BuscaDeGravacao

    /** Com a duracao do arquivo, para separar versoes de mesmo titulo. */
    suspend fun consultar(title: String, artist: String, duracaoMs: Long?): BuscaDeGravacao =
        consultar(title, artist)
}

/**
 * MusicBrainz primeiro; o Discogs quando o MusicBrainz nao tem a faixa OU
 * recusa responder (503/rate limit). Achado apos recusa vem marcado. Recusa com
 * Discogs respondendo "nao tenho" vira [BuscaDeGravacao.RecusadaSemAchado], que
 * nao pausa a varredura; so [BuscaDeGravacao.SemResposta] (nenhuma fonte) pausa.
 * Apos [LIMITE_DE_RECUSAS] recusas seguidas o MusicBrainz descansa por
 * [PAUSA_MS], para nao gastar ~15 s de retentativa por faixa.
 */
@Singleton
class BuscadorDeGravacao internal constructor(
    private val principal: FonteDeGravacao,
    private val planoB: FonteDeGravacao,
    private val agora: () -> Long,
) {
    internal constructor(principal: FonteDeGravacao, planoB: FonteDeGravacao) :
        this(principal, planoB, System::currentTimeMillis)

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

    @Volatile private var recusas = 0

    @Volatile private var descansaAte = 0L

    suspend fun consultar(title: String, artist: String, duracaoMs: Long? = null): BuscaDeGravacao {
        val temPlanoB = planoB.podeConsultar(title, artist)
        if (temPlanoB && agora() < descansaAte) return aposRecusa(title, artist)
        return when (val busca = principal.consultar(title, artist, duracaoMs)) {
            BuscaDeGravacao.SemResposta, BuscaDeGravacao.RecusadaSemAchado -> {
                if (++recusas >= LIMITE_DE_RECUSAS) descansaAte = agora() + PAUSA_MS
                com.example.ytdown.utils.LocalLogger.warning(
                    "MusicBrainz recusou \"$artist - $title\"; tentando o Discogs",
                    tag = "BuscadorDeGravacao",
                )
                if (temPlanoB) aposRecusa(title, artist) else BuscaDeGravacao.SemResposta
            }
            BuscaDeGravacao.NaoEncontrada -> {
                recusas = 0
                planoB.consultar(title, artist)
            }
            is BuscaDeGravacao.Encontrada -> busca.also { recusas = 0 }
        }
    }

    private suspend fun aposRecusa(title: String, artist: String): BuscaDeGravacao =
        when (val doPlanoB = planoB.consultar(title, artist)) {
            is BuscaDeGravacao.Encontrada -> doPlanoB.copy(recusadoPeloMusicBrainz = true)
            BuscaDeGravacao.NaoEncontrada, BuscaDeGravacao.RecusadaSemAchado -> BuscaDeGravacao.RecusadaSemAchado
            BuscaDeGravacao.SemResposta -> BuscaDeGravacao.SemResposta
        }

    private companion object {
        const val LIMITE_DE_RECUSAS = 3
        const val PAUSA_MS = 5 * 60 * 1000L
    }
}
