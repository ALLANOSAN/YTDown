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
 *
 * O tempo-limite ([TEMPO_MAXIMO_MS]) conta só o trabalho de quem tem o lock: contando a espera,
 * o segundo download estourava enquanto o primeiro montava a sessão e derrubava a sessão boa.
 */
@Singleton
class PoTokenPelaWebView internal constructor(
    private val montador: MontadorDeSessao,
    private val relogio: () -> Long,
) : FornecedorDePoToken {

    // Parâmetro simples, não propriedade: o qualificador fica só no parâmetro, que é onde o Hilt
    // lê (sem o aviso KT-73255 que a propriedade `private val context` dava).
    @Inject
    constructor(@ApplicationContext context: Context) :
        this(MontadorPelaWebView(context.applicationContext), System::currentTimeMillis)

    private val mutex = Mutex()
    private val validade = ValidadeDoPoToken()
    private val geracao = GeracaoDaSessao()
    private var minter: MinterDePoToken? = null

    override suspend fun obter(videoId: String): CredencialDoYouTube? = mutex.withLock {
        var emPausa = false
        // Sessão que esta chamada usou ou montou: só ela pode ser derrubada pela falha desta chamada.
        var usada = GeracaoDaSessao.NENHUMA
        val semIntegridade = try {
            withTimeoutOrNull(TEMPO_MAXIMO_MS) {
                obterNaVez(videoId) { usada = it } ?: null.also { emPausa = true }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            falhou(usada, "Falha ao gerar o PO token", e)
            return@withLock null
        }
        when {
            semIntegridade != null -> Unit
            // Pausa depois de uma falha recente: não conta como falha nova (senão a pausa nunca acaba).
            emPausa -> LocalLogger.debug("PO token em pausa após falha recente", tag = TAG)
            else -> falhou(usada, "PO token: estourou ${TEMPO_MAXIMO_MS / 1000} s", null)
        }
        // Fora do teto do WebPO: o token de integridade tem prazo próprio e nunca derruba a sessão.
        semIntegridade?.let { comIntegridade(it) }
            ?.also { LocalLogger.debug("PO token pronto: $it", tag = TAG) }
    }

    /** null só quando está na pausa após falha; o resto ou devolve credencial ou lança. Chamado com o lock. */
    private suspend fun obterNaVez(videoId: String, usou: (Long) -> Unit): CredencialDoYouTube? {
        val agora = relogio()
        validade.emCache(videoId, agora)?.let { return it }
        if (validade.sessaoValida(agora)) {
            usou(geracao.atual)
        } else {
            if (!validade.podeTentar(agora)) return null
            montarSessao(usou)
        }
        // Token de player falhar não derruba a sessão: o GVS sozinho ainda ajuda o yt-dlp.
        try {
            validade.guardarPlayer(videoId, minterVivo().cunhar(videoId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LocalLogger.debug("Token de player falhou para $videoId: ${e.message}", tag = TAG)
        }
        return validade.credencial(videoId, relogio()) ?: throw IllegalStateException("sessão venceu")
    }

    /**
     * Soma o token de integridade Android (para os clientes de app) à credencial WebPO. Falha ou
     * demora dele não derruba a sessão nem o download: o Python segue com o token Web e o yt-dlp.
     */
    private suspend fun comIntegridade(credencial: CredencialDoYouTube): CredencialDoYouTube {
        val integridade = try {
            withTimeoutOrNull(TEMPO_DO_TOKEN_DE_INTEGRIDADE_MS) { montador.tokenDeIntegridade(credencial.visitorData) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LocalLogger.debug("Token de integridade Android indisponível: ${e.message}", tag = TAG)
            null
        }
        return credencial.copy(poTokenIntegrity = integridade)
    }

    private suspend fun montarSessao(usou: (Long) -> Unit) {
        minter?.fechar()
        minter = null
        // Geração nova antes de criar: a falha no meio da montagem derruba esta sessão, não a anterior.
        usou(geracao.nova())
        val inicio = relogio()
        val novo = montador.criarMinter()
        minter = novo
        val visitorData = montador.visitorData()
        val gvs = novo.cunhar(visitorData)
        validade.iniciarSessao(visitorData, gvs, relogio(), novo.segundosDoIntegrity)
        LocalLogger.debug("Sessão do BotGuard montada em ${relogio() - inicio} ms", tag = TAG)
    }

    private fun minterVivo(): MinterDePoToken =
        minter?.takeUnless { it.fechado } ?: throw IllegalStateException("sem minter")

    /** Chamado com o lock. Sessão pela metade não serve: na próxima tentativa monta tudo de novo. */
    private suspend fun falhou(usada: Long, mensagem: String, e: Exception?) {
        if (geracao.ehAtual(usada)) {
            validade.invalidar()
            validade.registrarFalha(relogio())
            runCatching { minter?.fechar() }
            minter = null
        }
        LocalLogger.error("$mensagem; download segue pelo yt-dlp sem token", e, TAG)
    }

    companion object {
        private const val TAG = "PoToken"

        /** Teto para gerar o token (sem contar a espera pelo lock); passou disso o download segue sem ele. */
        const val TEMPO_MAXIMO_MS = 15_000L

        /** Teto só do token de integridade Android: o WebPO já pode sair mesmo se ele travar. */
        const val TEMPO_DO_TOKEN_DE_INTEGRIDADE_MS = 8_000L
    }
}

/** O que a sessão precisa do BotGuard: a WebView no app, um falso no teste de JVM. */
interface MinterDePoToken {
    val fechado: Boolean

    /** Prazo do integrity token, em segundos (null = não veio). */
    val segundosDoIntegrity: Long?

    suspend fun cunhar(identificador: String): String

    suspend fun fechar()
}

/** Monta as peças de uma sessão nova. */
interface MontadorDeSessao {
    suspend fun criarMinter(): MinterDePoToken

    suspend fun visitorData(): String

    /** Token de integridade Android do visitorData; null = o download segue só com o token Web. */
    suspend fun tokenDeIntegridade(visitorData: String): String? = null
}

/** Número de cada sessão montada: a falha de uma chamada só derruba a sessão dela. */
class GeracaoDaSessao {
    var atual = NENHUMA
        private set

    fun nova(): Long = ++atual

    fun ehAtual(geracao: Long): Boolean = geracao != NENHUMA && geracao == atual

    companion object {
        const val NENHUMA = 0L
    }
}

private class MontadorPelaWebView(
    private val context: Context,
    private val http: HttpDoBotGuard = HttpOkDoBotGuard(),
    private val integridade: GeradorDeIntegridadeAndroid = GeradorDeIntegridadeAndroid(
        lerAsset = { context.assets.open(ProtocoloDeIntegridade.ASSET).use { it.readBytes() } },
        http = HttpOkIntegridade(),
    ),
) : MontadorDeSessao {
    override suspend fun criarMinter(): MinterDePoToken = MinterDoBotGuard.criar(context, http)

    override suspend fun visitorData(): String = ProtocoloDoBotGuard.lerVisitorData(
        http.postar(ProtocoloDoBotGuard.URL_VISITOR_ID, ProtocoloDoBotGuard.corpoDoVisitorId(), "application/json"),
    ) ?: throw IllegalStateException("visitor_id sem visitorData")

    override suspend fun tokenDeIntegridade(visitorData: String): String? = try {
        integridade.obter(visitorData)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        LocalLogger.error("Token de integridade Android falhou; download segue sem ele", e, "PoToken")
        null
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
