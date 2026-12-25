package com.example.ytdown

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ytdown.core.youtube.CredencialDoYouTube
import com.example.ytdown.core.youtube.PoTokenPelaWebView
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * O PO token gerado pela WebView escondida passa pelo "confirme que não é robô" do YouTube.
 *
 * Gera a credencial de verdade (rede, BotGuard) e, com ela, pede direto o `youtubei/v1/player` por
 * alguns clientes (números do INNERTUBE_CLIENTS do yt-dlp 2026.12.12). Passa se ao menos um cliente
 * responde OK com uma URL (ou signatureCipher) de áudio. O resultado de cada cliente vai para o
 * logcat (tag PoTokenNoAparelho), para saber qual o Python deve preferir.
 *
 * Rodar à mão com am instrument (connectedAndroidTest desinstala o app e apaga o banco).
 */
class PoTokenNoAparelhoTest {

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    // `-e video ID` troca o video e `-e semToken true` pede sem o token de player: separa o efeito
    // do token do efeito do video (um muito popular pode passar no bot-check sem token nenhum).
    private val argumentos get() = InstrumentationRegistry.getArguments()
    private val video get() = argumentos.getString("video") ?: VIDEO
    private val semToken get() = argumentos.getString("semToken") == "true"
    private val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()

    private class Cliente(
        val apelido: String,
        val nome: String,
        val numero: Int,
        val versao: String,
        val userAgent: String,
        val extras: Map<String, Any> = emptyMap(),
    )

    private val clientes = listOf(
        Cliente(
            "mweb", "MWEB", 2, "2.20260708.05.00",
            "Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1,gzip(gfe)",
        ),
        Cliente(
            "web", "WEB", 1, "2.20260708.00.00",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36,gzip(gfe)",
        ),
        Cliente(
            "android_vr", "ANDROID_VR", 28, "1.65.10",
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            mapOf("deviceMake" to "Oculus", "deviceModel" to "Quest 3", "androidSdkVersion" to 32, "osName" to "Android", "osVersion" to "12L"),
        ),
        Cliente(
            "ios", "IOS", 5, "21.26.4",
            "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82"),
        ),
    )

    @Test
    fun credencialDeVerdadeDestravaOPlayer() = runBlocking {
        val fornecedor = PoTokenPelaWebView(ctx)
        val inicio = System.currentTimeMillis()
        val credencial = fornecedor.obter(video)
        Log.i(TAG, "credencial em ${System.currentTimeMillis() - inicio} ms: $credencial")
        assertNotNull("BotGuard não gerou credencial (ver logcat tag PoToken)", credencial)
        credencial!!
        assertTrue("GVS curto demais", credencial.poTokenGvs.length > 16)
        assertTrue("sem token de player", (credencial.poTokenPlayer?.length ?: 0) > 16)

        // Segunda chamada: sessão reaproveitada, só cunha (tem de ser bem mais rápida).
        val outro = System.currentTimeMillis()
        val segunda = fornecedor.obter(OUTRO_VIDEO)
        Log.i(TAG, "segunda credencial em ${System.currentTimeMillis() - outro} ms")
        assertNotNull(segunda)

        val resultados = clientes.map { it.apelido to pedirPlayer(it, credencial) }
        resultados.forEach { (apelido, r) -> Log.i(TAG, "$apelido: $r") }
        assertTrue(
            "nenhum cliente devolveu áudio com o token: $resultados",
            resultados.any { (_, r) -> r.startsWith("OK") && "audio" in r },
        )
    }

    /** "OK audio=N url=M" ou o status/motivo do YouTube. */
    private fun pedirPlayer(c: Cliente, cred: CredencialDoYouTube): String = runCatching {
        val cliente = JSONObject()
            .put("clientName", c.nome).put("clientVersion", c.versao).put("userAgent", c.userAgent)
            .put("hl", "en").put("visitorData", cred.visitorData)
        c.extras.forEach { (k, v) -> cliente.put(k, v) }
        val corpo = JSONObject()
            .put("context", JSONObject().put("client", cliente))
            .put("videoId", video)
            .put("contentCheckOk", true).put("racyCheckOk", true)
            .apply { cred.poTokenPlayer?.takeUnless { semToken }?.let { put("serviceIntegrityDimensions", JSONObject().put("poToken", it)) } }
        val pedido = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(corpo.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", c.userAgent)
            .header("X-YouTube-Client-Name", c.numero.toString())
            .header("X-YouTube-Client-Version", c.versao)
            .header("X-Goog-Visitor-Id", cred.visitorData)
            .header("Origin", "https://www.youtube.com")
            .build()
        http.newCall(pedido).execute().use { resposta ->
            val json = JSONObject(resposta.body?.string().orEmpty())
            val status = json.optJSONObject("playabilityStatus")
            val estado = status?.optString("status").orEmpty()
            if (estado != "OK") return@use "$estado: ${status?.optString("reason")}"
            val formatos = json.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")
            val audios = (0 until (formatos?.length() ?: 0)).map { formatos!!.getJSONObject(it) }
                .filter { it.optString("mimeType").startsWith("audio/") }
            val comUrl = audios.count { it.has("url") || it.has("signatureCipher") }
            if (comUrl == 0) return@use "OK sem url de áudio (${audios.size} formatos)"
            // Baixa os primeiros 128 KB do 140 (ou do primeiro com URL): URL que vem mas leva 403
            // sem o token GVS nao serve para nada.
            val alvo = audios.firstOrNull { it.optInt("itag") == 140 && it.has("url") } ?: audios.firstOrNull { it.has("url") }
            val baixa = alvo?.let { f ->
                val r = Request.Builder().url(f.getString("url")).header("User-Agent", c.userAgent)
                    .header("Range", "bytes=0-131071").build()
                http.newCall(r).execute().use { "itag ${f.optInt("itag")} HTTP ${it.code} ${it.body?.bytes()?.size ?: 0} bytes" }
            } ?: "so signatureCipher"
            "OK audio=${audios.size} url=$comUrl; $baixa"
        }
    }.getOrElse { "erro: ${it.message}" }

    private companion object {
        const val TAG = "PoTokenNoAparelho"
        const val VIDEO = "dQw4w9WgXcQ"
        const val OUTRO_VIDEO = "jNQXAC9IVRw"
    }
}
