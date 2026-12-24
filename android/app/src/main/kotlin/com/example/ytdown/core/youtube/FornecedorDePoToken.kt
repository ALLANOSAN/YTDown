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
 * [poTokenPlayer] é amarrado ao id do vídeo.
 */
data class CredencialDoYouTube(
    val visitorData: String,
    val poTokenGvs: String,
    val poTokenPlayer: String?,
) {
    /** Contrato com `download_video(..., credencial_json)`: as três chaves sempre presentes. */
    fun paraJson(): String = GSON.toJson(
        JsonObject().apply {
            addProperty("visitor_data", visitorData)
            addProperty("po_token_gvs", poTokenGvs)
            addProperty("po_token_player", poTokenPlayer)
        },
    )

    // Token é credencial: nunca inteiro em log nem em Crashlytics.
    override fun toString(): String =
        "CredencialDoYouTube(visitorData=${visitorData.take(6)}…, gvs=${poTokenGvs.take(6)}…, player=${poTokenPlayer?.take(6)?.plus("…")})"

    private companion object {
        val GSON = GsonBuilder().serializeNulls().disableHtmlEscaping().create()
    }
}
