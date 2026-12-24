package com.example.ytdown.core.youtube

/**
 * Regras de cache da sessão do BotGuard, sem relógio nem I/O (o tempo entra como parâmetro).
 *
 * - A sessão (integrity token + token GVS amarrado ao visitorData) vale o prazo que o GenerateIT
 *   devolve, menos [MARGEM_MS], para renovar antes de vencer no meio de um download.
 * - Tokens de player são por vídeo e só valem dentro da sessão em que foram cunhados.
 */
class ValidadeDoPoToken(private val maxPlayers: Int = 30) {

    private data class Sessao(val visitorData: String, val poTokenGvs: String, val venceEmMs: Long)

    private var sessao: Sessao? = null
    private var ultimaFalhaMs: Long? = null

    // accessOrder = true: o mais usado fica, o mais antigo sai primeiro.
    private val players = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > maxPlayers
    }

    fun iniciarSessao(visitorData: String, poTokenGvs: String, agoraMs: Long, segundosDoYouTube: Long?) {
        sessao = Sessao(visitorData, poTokenGvs, venceEm(agoraMs, segundosDoYouTube))
        players.clear()
        ultimaFalhaMs = null
    }

    /** BotGuard quebrado não pode fazer cada download da fila esperar o tempo máximo de novo. */
    fun registrarFalha(agoraMs: Long) {
        ultimaFalhaMs = agoraMs
    }

    fun podeTentar(agoraMs: Long): Boolean = ultimaFalhaMs?.let { agoraMs - it >= PAUSA_APOS_FALHA_MS } ?: true

    fun sessaoValida(agoraMs: Long): Boolean {
        val atual = sessao ?: return false
        if (agoraMs < atual.venceEmMs) return true
        invalidar()
        return false
    }

    fun guardarPlayer(videoId: String, token: String) {
        players[videoId] = token
    }

    /** Só devolve se já tem o token de player deste vídeo: nada a cunhar. */
    fun emCache(videoId: String, agoraMs: Long): CredencialDoYouTube? {
        if (!sessaoValida(agoraMs)) return null
        val player = players[videoId] ?: return null
        return sessao?.let { CredencialDoYouTube(it.visitorData, it.poTokenGvs, player) }
    }

    /** A sessão com o token de player, se houver; sem ele o GVS ainda serve. */
    fun credencial(videoId: String, agoraMs: Long): CredencialDoYouTube? {
        if (!sessaoValida(agoraMs)) return null
        return sessao?.let { CredencialDoYouTube(it.visitorData, it.poTokenGvs, players[videoId]) }
    }

    fun invalidar() {
        sessao = null
        players.clear()
    }

    companion object {
        /** Renova 10 min antes do prazo do YouTube. */
        const val MARGEM_MS = 10 * 60 * 1000L

        /** Depois de uma falha, os downloads seguem sem token por 5 min antes de tentar de novo. */
        const val PAUSA_APOS_FALHA_MS = 5 * 60 * 1000L

        /** Sem prazo na resposta: 6 h (o YouTube costuma dar 12 h). */
        const val PRAZO_PADRAO_S = 6 * 3_600L

        /** Prazo curto demais para a margem: usa metade dele em vez de vencer na hora. */
        fun venceEm(agoraMs: Long, segundosDoYouTube: Long?): Long {
            val prazoMs = (segundosDoYouTube?.takeIf { it > 0 } ?: PRAZO_PADRAO_S) * 1000
            val util = if (prazoMs > 2 * MARGEM_MS) prazoMs - MARGEM_MS else prazoMs / 2
            return agoraMs + util
        }
    }
}
