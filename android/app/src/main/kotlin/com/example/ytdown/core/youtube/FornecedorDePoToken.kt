package com.example.ytdown.core.youtube

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject

/**
 * Gera a prova de que o pedido vem de um navegador de verdade (PO token do BotGuard), para o yt-dlp
 * passar pelo "confirme que não é robô" do YouTube no IP marcado.
 */
interface FornecedorDePoToken {
    /** null = não deu (sem rede, BotGuard mudou, estourou o tempo); nunca lança. */
    suspend fun obter(videoId: String): CredencialDoYouTube?
}

/**
 * O que o Python passa ao yt-dlp. [poTokenGvs] é amarrado ao [visitorData] (vale pela sessão);
 * [poTokenPlayer] é o WebPO do vídeo (clientes web); [poTokenIntegrity] é o token de integridade
 * Android (DroidGuard), que os clientes de app mandam em serviceIntegrityDimensions.
 */
data class CredencialDoYouTube(
    val visitorData: String,
    val poTokenGvs: String,
    val poTokenPlayer: String?,
    val poTokenIntegrity: String? = null,
) {
    /** Contrato com `download_video(..., credencial_json)`: as quatro chaves sempre presentes. */
    fun paraJson(): String = GSON.toJson(
        JsonObject().apply {
            addProperty("visitor_data", visitorData)
            addProperty("po_token_gvs", poTokenGvs)
            addProperty("po_token_player", poTokenPlayer)
            addProperty("po_token_android", poTokenIntegrity)
        },
    )

    // Token é credencial: nunca inteiro em log nem em Crashlytics.
    override fun toString(): String =
        "CredencialDoYouTube(visitorData=${visitorData.take(6)}…, gvs=${poTokenGvs.take(6)}…, " +
            "player=${poTokenPlayer?.take(6)?.plus("…")}, android=${poTokenIntegrity?.take(6)?.plus("…")})"

    private companion object {
        val GSON = GsonBuilder().serializeNulls().disableHtmlEscaping().create()
    }
}
