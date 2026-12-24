package com.example.ytdown.core.youtube

import android.content.Context
import com.example.ytdown.utils.LocalLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * PO token gerado no aparelho, como o SnapTube faz: uma WebView escondida roda o BotGuard.
 *
 * A sessão (WebView + integrity token + token GVS) é montada uma vez e reaproveitada até
 * [ValidadeDoPoToken] mandar renovar; depois cada vídeo só cunha o seu token de player.
 * Downloads em paralelo passam um de cada vez pelo [mutex]: o primeiro monta, os outros só cunham.
 */
@Singleton
class PoTokenPelaWebView @Inject constructor(
    @ApplicationContext private val context: Context,
) : FornecedorDePoToken {

    private val mutex = Mutex()
    private val validade = ValidadeDoPoToken()
    private val http = HttpOkDoBotGuard()
    private var minter: MinterDoBotGuard? = null

    override suspend fun obter(videoId: String): CredencialDoYouTube? {
        var emPausa = false
        val credencial = try {
            withTimeoutOrNull(TEMPO_MAXIMO_MS) {
                mutex.withLock { obterNaVez(videoId) ?: null.also { emPausa = true } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            falhou("Falha ao gerar o PO token", e)
            return null
        }
        when {
            credencial != null -> Unit
            // Pausa depois de uma falha recente: não conta como falha nova (senão a pausa nunca acaba).
            emPausa -> LocalLogger.debug("PO token em pausa após falha recente", tag = TAG)
            else -> falhou("PO token: estourou ${TEMPO_MAXIMO_MS / 1000} s", null)
        }
        return credencial
    }

    /** null só quando está na pausa após falha; o resto ou devolve credencial ou lança. */
    private suspend fun obterNaVez(videoId: String): CredencialDoYouTube? {
        val agora = System.currentTimeMillis()
        validade.emCache(videoId, agora)?.let { return it }
        if (!validade.sessaoValida(agora)) {
            if (!validade.podeTentar(agora)) return null
            montarSessao()
        }
        // Token de player falhar não derruba a sessão: o GVS sozinho ainda ajuda o yt-dlp.
        runCatching { minterVivo().cunhar(videoId) }
            .onSuccess { validade.guardarPlayer(videoId, it) }
            .onFailure { LocalLogger.debug("Token de player falhou para $videoId: ${it.message}", tag = TAG) }
        return (validade.credencial(videoId, System.currentTimeMillis()) ?: throw IllegalStateException("sessão venceu"))
            .also { LocalLogger.debug("PO token pronto: $it", tag = TAG) }
    }

    private suspend fun montarSessao() {
        minter?.fechar()
        minter = null
        val inicio = System.currentTimeMillis()
        val novo = MinterDoBotGuard.criar(context, http)
        minter = novo
        val visitorData = ProtocoloDoBotGuard.lerVisitorData(
            http.postar(ProtocoloDoBotGuard.URL_VISITOR_ID, ProtocoloDoBotGuard.corpoDoVisitorId(), "application/json"),
        ) ?: throw IllegalStateException("visitor_id sem visitorData")
        val gvs = novo.cunhar(visitorData)
        validade.iniciarSessao(visitorData, gvs, System.currentTimeMillis(), novo.segundosDoIntegrity)
        LocalLogger.debug("Sessão do BotGuard montada em ${System.currentTimeMillis() - inicio} ms", tag = TAG)
    }

    private fun minterVivo(): MinterDoBotGuard =
        minter?.takeUnless { it.fechado } ?: throw IllegalStateException("sem minter")

    private suspend fun falhou(mensagem: String, e: Exception?) {
        // Sessão pela metade não serve: na próxima tentativa monta tudo de novo.
        mutex.withLock {
            validade.invalidar()
            validade.registrarFalha(System.currentTimeMillis())
            runCatching { minter?.fechar() }
            minter = null
        }
        LocalLogger.error("$mensagem; download segue pelo yt-dlp sem token", e, TAG)
    }

    companion object {
        private const val TAG = "PoToken"

        /** Teto para gerar o token; passou disso o download segue sem ele. */
        const val TEMPO_MAXIMO_MS = 15_000L
    }
}

/** [HttpDoBotGuard] pelo OkHttp, com os cabeçalhos que a página do YouTube manda. */
class HttpOkDoBotGuard(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .build(),
) : HttpDoBotGuard {

    override suspend fun postar(url: String, corpo: String, tipo: String): String = executar(
        Request.Builder().url(url)
            .post(corpo.toRequestBody(tipo.toMediaType()))
            .header("Accept", "application/json")
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/")
            .apply {
                // Chave do WebAnti-Abuse só nos endpoints jnn: no innertube ela não é a chave certa.
                if ("/api/jnn/" in url) {
                    header("x-goog-api-key", ProtocoloDoBotGuard.GOOG_API_KEY)
                    header("x-user-agent", "grpc-web-javascript/0.1")
                }
            }
            .build(),
    )

    override suspend fun baixar(url: String): String = executar(Request.Builder().url(url).get().build())

    private suspend fun executar(pedido: Request): String = withContext(Dispatchers.IO) {
        val completo = pedido.newBuilder().header("User-Agent", ProtocoloDoBotGuard.USER_AGENT).build()
        client.newCall(completo).execute().use { resposta ->
            val corpo = resposta.body?.string().orEmpty()
            // Só o caminho na mensagem: nada de corpo (pode ter token) nem query.
            check(resposta.isSuccessful) { "HTTP ${resposta.code} em ${pedido.url.encodedPath}" }
            corpo
        }
    }
}
