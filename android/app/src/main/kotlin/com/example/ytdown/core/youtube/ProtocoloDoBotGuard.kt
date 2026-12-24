package com.example.ytdown.core.youtube

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Base64

/** O desafio que o Create devolve: o programa do BotGuard e a VM que o roda. */
data class DesafioDoBotGuard(
    val messageId: String?,
    val script: String?,
    val scriptUrl: String?,
    val interpreterHash: String?,
    val program: String,
    val globalName: String,
    val clientExperimentsStateBlob: String?,
) {
    /** Objeto que a função `ytdownRodarBotGuard` da página recebe. */
    fun paraJs(scriptBaixado: String? = null): String = ProtocoloDoBotGuard.GSON.toJson(
        JsonObject().apply {
            addProperty("messageId", messageId)
            add(
                "interpreterJavascript",
                JsonObject().apply {
                    addProperty("privateDoNotAccessOrElseSafeScriptWrappedValue", script ?: scriptBaixado)
                    addProperty("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue", scriptUrl)
                },
            )
            addProperty("interpreterHash", interpreterHash)
            addProperty("program", program)
            addProperty("globalName", globalName)
            addProperty("clientExperimentsStateBlob", clientExperimentsStateBlob)
        },
    )
}

/** Integrity token (bytes) e quanto tempo ele vale, em segundos. */
class IntegrityToken(val bytes: ByteArray, val segundos: Long?)

/**
 * As mensagens do BotGuard do YouTube, sem rede (puro, testável). Fluxo, conferido no LuanRT/BgUtils
 * e na wiki "PO Token Guide" do yt-dlp:
 *
 * 1. `POST jnn/v1/Create` com a requestKey → desafio (programa + VM, às vezes embaralhado).
 * 2. A página roda a VM e tira um snapshot → `botguardResponse` e a função de cunhar.
 * 3. `POST jnn/v1/GenerateIT` com o snapshot → integrity token + prazo.
 * 4. Cunhar para um identificador: visitorData → token GVS; videoId → token de player.
 */
object ProtocoloDoBotGuard {
    const val URL_CREATE = "https://www.youtube.com/api/jnn/v1/Create"
    const val URL_GENERATE_IT = "https://www.youtube.com/api/jnn/v1/GenerateIT"
    const val URL_VISITOR_ID = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false"

    /** requestKey pública da página do YouTube (a mesma do BgUtils). */
    const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"

    /** Chave pública de API do "waa" (WebAnti-Abuse) que a página do YouTube usa. */
    const val GOOG_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"

    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"

    /** Versão do cliente WEB (a do INNERTUBE_CLIENTS do yt-dlp 2026.12.12). */
    const val VERSAO_DO_CLIENTE_WEB = "2.20260708.00.00"

    internal val GSON = GsonBuilder().serializeNulls().disableHtmlEscaping().create()

    val CORPO_DO_CREATE: String = GSON.toJson(listOf(REQUEST_KEY))

    fun corpoDoGenerateIt(botguardResponse: String): String = GSON.toJson(listOf(REQUEST_KEY, botguardResponse))

    fun lerDesafio(corpo: String): DesafioDoBotGuard? = runCatching {
        val raiz = JsonParser.parseString(corpo).asJsonArray
        // Embaralhado: [?, "<base64 com cada byte -97>"]; senão o desafio vem pronto em [0].
        val segundo = raiz.getOrNull(1)
        val dados = if (segundo != null && segundo.isJsonPrimitive && segundo.asJsonPrimitive.isString) {
            val bytes = decodificarBase64(segundo.asString) ?: return null
            JsonParser.parseString(String(ByteArray(bytes.size) { (bytes[it] + 97).toByte() }, Charsets.UTF_8)).asJsonArray
        } else {
            raiz.getOrNull(0)?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        }
        DesafioDoBotGuard(
            messageId = dados.texto(0),
            script = dados.primeiroTexto(1),
            scriptUrl = dados.primeiroTexto(2),
            interpreterHash = dados.texto(3),
            program = dados.texto(4) ?: return null,
            globalName = dados.texto(5) ?: return null,
            clientExperimentsStateBlob = dados.texto(7),
        )
    }.getOrNull()

    fun lerIntegrityToken(corpo: String): IntegrityToken? = runCatching {
        val raiz = JsonParser.parseString(corpo).asJsonArray
        val token = raiz.texto(0) ?: return null
        val segundos = raiz.getOrNull(1)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong
        IntegrityToken(decodificarBase64(token) ?: return null, segundos)
    }.getOrNull()

    /** Bytes como literal JavaScript, sem sinal (o Kotlin tem byte com sinal). */
    fun uint8ArrayJs(bytes: ByteArray): String =
        bytes.joinToString(",", prefix = "new Uint8Array([", postfix = "])") { (it.toInt() and 0xFF).toString() }

    /** O token cunhado chega da página como "1,2,255"; o YouTube o quer em base64 web-safe. */
    fun base64DeBytesJs(lista: String): String? {
        if (lista.isBlank()) return null
        val bytes = lista.split(',').map { it.trim().toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }
        return Base64.getUrlEncoder().encodeToString(ByteArray(bytes.size) { bytes[it].toByte() })
    }

    fun corpoDoVisitorId(): String = GSON.toJson(
        JsonObject().apply {
            add(
                "context",
                JsonObject().apply {
                    add(
                        "client",
                        JsonObject().apply {
                            addProperty("clientName", "WEB")
                            addProperty("clientVersion", VERSAO_DO_CLIENTE_WEB)
                            addProperty("hl", "en")
                        },
                    )
                },
            )
        },
    )

    fun lerVisitorData(corpo: String): String? = runCatching {
        JsonParser.parseString(corpo).asJsonObject
            .getAsJsonObject("responseContext")
            ?.get("visitorData")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** Base64 padrão ou web-safe, com "=" ou "." de padding, ou sem padding. */
    private fun decodificarBase64(texto: String): ByteArray? = runCatching {
        val normal = texto.trim().replace('-', '+').replace('_', '/').replace('.', '=').trimEnd('=')
        Base64.getDecoder().decode(normal + "=".repeat((4 - normal.length % 4) % 4))
    }.getOrNull()

    private fun JsonArray.getOrNull(i: Int): JsonElement? = if (i < size()) get(i).takeUnless { it.isJsonNull } else null

    private fun JsonArray.texto(i: Int): String? =
        getOrNull(i)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    /** Os scripts vêm embrulhados: `[<wrapper>, "texto"]`; pega o primeiro texto do array. */
    private fun JsonArray.primeiroTexto(i: Int): String? =
        getOrNull(i)?.takeIf { it.isJsonArray }?.asJsonArray
            ?.firstOrNull { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
}
