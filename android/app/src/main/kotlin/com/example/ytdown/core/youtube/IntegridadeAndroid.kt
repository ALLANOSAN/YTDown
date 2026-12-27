package com.example.ytdown.core.youtube

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Resposta do getPoIntegrityToken (PotResponse do YouTube): desc, backup e prazo em segundos. */
class RespostaDeIntegridade(val desc: ByteArray, val backup: ByteArray, val segundos: Int?)

/**
 * O token de integridade Android (DroidGuard) que o SnapTube pede e manda em
 * `serviceIntegrityDimensions.poToken` dos clientes de app (ANDROID, ANDROID_VR, IOS).
 *
 * O corpo do POST (`assets/youtube/getpo_precoded`) e as chaves são os do o.C1836Ic do SnapTube.
 * O serviço hoje responde 200 com um PotResponse vazio (sem desc/backup); o Wire do SnapTube lê
 * campo ausente como ByteString vazio (não nulo), então ele aceita a resposta e monta o container
 * mesmo assim. Quando há `desc`, ele vai num PotDescriptor com o visitorData e é cifrado em
 * AES-GCM; o resultado vira `Container { content { encryptData, tokenData } }` em base64 url-safe.
 *
 * Puro e sem rede (o POST fica em [HttpIntegridade]); os bytes de teste estão em
 * [IntegridadeAndroidTest].
 */
object ProtocoloDeIntegridade {
    const val URL =
        "https://deviceintegritytokens-pa.googleapis.com/v1/getPoIntegrityToken" +
            "?alt=proto&key=AIzaSyBtL0AK6Hzgr69rQyeyhi-V1lmtsPGZd1M"
    const val ASSET = "youtube/getpo_precoded"
    const val TIPO = "application/x-protobuf"
    const val USER_AGENT = "GmsCore/250832016"
    const val PACOTE = "com.google.android.youtube"
    const val TEMPO_DO_DESCRITOR = 26

    // Mesmos bytes do C1836Ic: chave AES-128, prefixo do encryptData, IV fixo e assinatura do pacote.
    private val CHAVE = bytesHex("BA 34 42 F7 F1 18 34 F2 98 93 F3 D2 5F 8A 40 D7")
    private val PREFIXO = bytesHex("01 0E 01 6E DD")
    private val IV = ByteArray(12) { 1 }
    private val ASSINATURA = bytesHex(
        "3D 7A 12 23 01 9A A3 9D 9E A0 E3 43 6A B7 C0 89 " +
            "6B FB 4F B6 79 F4 DE 5F E7 C2 3F 32 6C 8F 99 4A",
    )

    /** PotResponse: desc (campo 1, bytes), time em segundos (campo 2, int32), backup (campo 3, bytes). */
    fun lerResposta(bytes: ByteArray): RespostaDeIntegridade? {
        var desc: ByteArray? = null
        var backup: ByteArray? = null
        var segundos: Int? = null
        var pos = 0
        try {
            while (pos < bytes.size) {
                val (chave, depoisDaChave) = lerVarint(bytes, pos)
                pos = depoisDaChave
                val campo = (chave ushr 3).toInt()
                when ((chave and 7L).toInt()) {
                    0 -> {
                        val (valor, depois) = lerVarint(bytes, pos)
                        pos = depois
                        if (campo == 2) segundos = valor.toInt()
                    }
                    1 -> pos += 8
                    2 -> {
                        val (tamanhoLongo, inicio) = lerVarint(bytes, pos)
                        val tamanho = tamanhoLongo.toInt()
                        if (tamanhoLongo < 0 || tamanhoLongo > bytes.size || tamanho < 0 || inicio + tamanho > bytes.size) {
                            return null
                        }
                        val fim = inicio + tamanho
                        if (campo == 1) desc = bytes.copyOfRange(inicio, fim)
                        if (campo == 3) backup = bytes.copyOfRange(inicio, fim)
                        pos = fim
                    }
                    5 -> pos += 4
                    else -> return null
                }
                if (pos < 0 || pos > bytes.size) return null
            }
        } catch (e: IllegalArgumentException) {
            return null
        }
        // Como o Wire do SnapTube (PotResponse.ADAPTER.decode): corpo valido sem desc/backup ainda
        // vira mensagem com ByteString vazio, nunca nulo. So formato quebrado recusa.
        return RespostaDeIntegridade(
            desc ?: ByteArray(0),
            backup ?: ByteArray(0),
            segundos,
        )
    }

    /** PotDescriptor cifrado e embrulhado em Container, em base64 url-safe sem padding (Base64 11). */
    fun montarToken(visitorData: String, desc: ByteArray, backup: ByteArray): String {
        require(visitorData.isNotBlank()) { "visitorData vazio" }
        val descritor = escrever { w ->
            w.inteiro(1, TEMPO_DO_DESCRITOR)
            w.bytes(2, visitorData.toByteArray(Charsets.UTF_8))
            w.bytes(3, PACOTE.toByteArray(Charsets.UTF_8))
            w.bytes(4, ASSINATURA)
            w.bytes(5, desc)
        }
        val encryptData = PREFIXO + IV + cifrar(descritor)
        val content = escrever { w ->
            w.bytes(1, encryptData)
            w.bytes(2, backup)
        }
        // ServiceIntegrityDimensions.Container { repeated Content content = 1 }
        val container = escrever { w -> w.bytes(1, content) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(container)
    }

    private fun cifrar(dados: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(CHAVE, "AES"), GCMParameterSpec(128, IV))
        return cipher.doFinal(dados)
    }

    private fun escrever(bloco: (EscritorProto) -> Unit): ByteArray =
        EscritorProto().apply(bloco).toByteArray()

    /** Lâ varint e devolve (valor, posição depois dele); IllegalArgumentException se truncado. */
    private fun lerVarint(bytes: ByteArray, inicio: Int): Pair<Long, Int> {
        var valor = 0L
        var pos = inicio
        for (i in 0 until 10) {
            if (pos >= bytes.size) throw IllegalArgumentException("varint truncado")
            val byte = bytes[pos].toInt() and 0xFF
            pos++
            valor = valor or ((byte and 0x7F).toLong() shl (7 * i))
            if (byte and 0x80 == 0) return valor to pos
        }
        throw IllegalArgumentException("varint longo demais")
    }

    private fun bytesHex(texto: String): ByteArray =
        texto.split(" ").filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()

    /** Escritor protobuf mínimo (varint e length-delimited), na ordem dos campos do Wire. */
    private class EscritorProto {
        private val saida = ByteArrayOutputStream()

        fun inteiro(campo: Int, valor: Int) {
            chave(campo, 0)
            varint(valor.toLong())
        }

        fun bytes(campo: Int, valor: ByteArray) {
            chave(campo, 2)
            varint(valor.size.toLong())
            saida.write(valor)
        }

        private fun chave(campo: Int, tipo: Int) = varint(((campo shl 3) or tipo).toLong())

        private fun varint(valorInicial: Long) {
            var valor = valorInicial
            while (true) {
                if (valor and 0x7FL.inv() == 0L) {
                    saida.write(valor.toInt())
                    return
                }
                saida.write(((valor and 0x7F) or 0x80).toInt())
                valor = valor ushr 7
            }
        }

        fun toByteArray(): ByteArray = saida.toByteArray()
    }
}

/**
 * Cache do token de integridade pelo visitorData, como o C1678Gc do SnapTube: vale o `time` da
 * resposta menos 30 min, com piso de 5 min; sem prazo (ou <= 0), 7200 s. visitorData novo ou
 * vencido pede outro.
 */
class CacheDeIntegridade {
    private data class Entrada(val visitorData: String, val token: String, val expiraEmMs: Long)

    private var atual: Entrada? = null

    fun obter(visitorData: String, agoraMs: Long): String? =
        atual?.takeIf { it.visitorData == visitorData && agoraMs < it.expiraEmMs }?.token

    fun guardar(visitorData: String, token: String, agoraMs: Long, segundos: Int?) {
        atual = Entrada(visitorData, token, agoraMs + validadeMs(segundos))
    }

    fun invalidar() {
        atual = null
    }

    companion object {
        const val PISO_MS = 5 * 60 * 1000L
        const val REDUCAO_S = 1_800L
        const val PRAZO_PADRAO_S = 7_200L

        fun validadeMs(segundos: Int?): Long {
            val prazo = if (segundos == null || segundos <= 0) PRAZO_PADRAO_S else segundos.toLong()
            return maxOf(PISO_MS, (prazo - REDUCAO_S) * 1_000)
        }
    }
}

/** POST binário do getPoIntegrityToken, fora da WebView (fake nos testes de JVM). */
interface HttpIntegridade {
    /** Deve mandar content-type application/x-protobuf e User-Agent do GmsCore; lança em HTTP != 2xx. */
    suspend fun postar(url: String, corpo: ByteArray): ByteArray
}

/** [HttpIntegridade] pelo OkHttp, com timeout total de 10 s como o C1271Ay0 do SnapTube. */
class HttpOkIntegridade(
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build(),
) : HttpIntegridade {
    override suspend fun postar(url: String, corpo: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        val pedido = Request.Builder().url(url)
            .post(corpo.toRequestBody(ProtocoloDeIntegridade.TIPO.toMediaType()))
            .header("User-Agent", ProtocoloDeIntegridade.USER_AGENT)
            .build()
        client.newCall(pedido).execute().use { resposta ->
            // Só o caminho na mensagem: o corpo pode carregar token.
            check(resposta.isSuccessful) { "HTTP ${resposta.code} em ${pedido.url.encodedPath}" }
            resposta.body?.bytes() ?: throw IllegalStateException("resposta vazia em ${pedido.url.encodedPath}")
        }
    }
}

/**
 * Porto do C1836Ic + cache do Parser.addPlayerPoToken: POSTa o asset precodificado, lê o
 * PotResponse e monta o token do visitorData. O cache evita um POST por download; depois de uma
 * falha fica [PAUSA_APOS_FALHA_MS] em pausa para não atrasar cada download da fila.
 */
class GeradorDeIntegridadeAndroid(
    private val lerAsset: () -> ByteArray,
    private val http: HttpIntegridade,
    private val relogio: () -> Long = System::currentTimeMillis,
    private val cache: CacheDeIntegridade = CacheDeIntegridade(),
) {
    private var ultimaFalhaMs: Long? = null

    /** Devolve null só quando está em pausa após falha recente; nas demais falhas lança. */
    suspend fun obter(visitorData: String): String? {
        require(visitorData.isNotBlank()) { "visitorData vazio" }
        val agora = relogio()
        cache.obter(visitorData, agora)?.let { return it }
        if (!podeTentar(agora)) return null
        return try {
            val resposta = ProtocoloDeIntegridade.lerResposta(
                http.postar(ProtocoloDeIntegridade.URL, lerAsset()),
            ) ?: throw IllegalStateException("invalid response")
            ProtocoloDeIntegridade.montarToken(visitorData, resposta.desc, resposta.backup).also {
                cache.guardar(visitorData, it, relogio(), resposta.segundos)
                ultimaFalhaMs = null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ultimaFalhaMs = relogio()
            throw e
        }
    }

    private fun podeTentar(agoraMs: Long): Boolean =
        ultimaFalhaMs?.let { agoraMs - it >= PAUSA_APOS_FALHA_MS } ?: true

    companion object {
        const val PAUSA_APOS_FALHA_MS = 5 * 60 * 1000L
    }
}
