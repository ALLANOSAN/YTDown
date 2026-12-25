package com.example.ytdown.core.youtube

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.ytdown.utils.LocalLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Motor de JavaScript do yt-dlp: os desafios n/sig do YouTube rodam no V8 da WebView (com JIT), não no
 * QuickJS embutido (interpretador). No computador, o mesmo script de 3,5 MB: node 1,1 s, qjs 10,3 s;
 * no aparelho o QuickJS levava ~11,5 s + ~7,5 s por música (24/12/2026).
 *
 * O Python (`motor_js.py`) recebe esta instância por `definir_motor_js` ([com.example.ytdown.core.business.YtDlpWrapper])
 * e chama [avaliar] da thread do download. A WebView é escondida (sem tela), sem rede, sem arquivos, criada
 * só no primeiro desafio e reaproveitada; tempo esgotado ou renderer morto descartam a WebView e o
 * próximo desafio cria outra. Qualquer exceção aqui faz o yt-dlp cair no QuickJS.
 */
@Singleton
class MotorJsDaWebView internal constructor(private val motor: MotorJsSerial) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        MotorJsSerial(
            fabrica = { ContextoDaWebView.criar(context.applicationContext) },
            tempoLimiteMs = TEMPO_LIMITE_MS,
            esperaMaximaMs = ESPERA_MAXIMA_MS,
            naThreadPrincipal = { Looper.myLooper() == Looper.getMainLooper() },
        ),
    )

    /** Chamado pelo Python (Chaquopy), bloqueante. Devolve o que o script imprimiu com console.log. */
    fun avaliar(script: String): String {
        val inicio = System.nanoTime()
        return try {
            motor.avaliar(script).also {
                LocalLogger.debug("Desafio de JS: ${script.length / 1024} KB em ${desde(inicio)} ms", tag = TAG)
            }
        } catch (e: Exception) {
            LocalLogger.error("Motor de JS da WebView falhou em ${desde(inicio)} ms; yt-dlp usa o QuickJS", e, TAG)
            throw e
        }
    }

    private fun desde(inicio: Long) = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - inicio)

    companion object {
        private const val TAG = "MotorJs"

        /** Teto de um desafio. O V8 resolve em 1-2 s; o QuickJS, a reserva, leva ~10 s. */
        const val TEMPO_LIMITE_MS = 20_000L

        /** Teto da espera pela vez (o outro download resolvendo o dele). */
        const val ESPERA_MAXIMA_MS = 45_000L

        /** Teto para a WebView nova carregar a página vazia. */
        const val TEMPO_PARA_CRIAR_MS = 10_000L
    }
}

/** A WebView escondida. Tudo nela acontece na thread principal; [criar] bloqueia quem chama (thread de fundo). */
private class ContextoDaWebView private constructor() : ContextoJs {
    private val principal = Handler(Looper.getMainLooper())
    private val pendente = AtomicReference<((Result<String?>) -> Unit)?>()
    private var webView: WebView? = null // só na thread principal

    @Volatile
    private var morto = false

    override fun avaliar(script: String, aoTerminar: (Result<String?>) -> Unit) {
        pendente.set(aoTerminar)
        principal.post {
            val wv = webView
            if (morto || wv == null) {
                terminar(Result.failure(IllegalStateException("WebView descartada")))
                return@post
            }
            try {
                wv.evaluateJavascript(script) { valor -> terminar(Result.success(valor)) }
            } catch (t: Throwable) {
                terminar(Result.failure(t))
            }
        }
    }

    override fun descartar() {
        morto = true
        terminar(Result.failure(IllegalStateException("WebView descartada")))
        principal.post { destruir() }
    }

    private fun terminar(r: Result<String?>) {
        pendente.getAndSet(null)?.invoke(r)
    }

    private fun destruir() {
        val wv = webView ?: return
        webView = null
        runCatching {
            wv.stopLoading()
            wv.destroy()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun montar(context: Context, pronta: CountDownLatch) {
        webView = WebView(context).apply {
            settings.javaScriptEnabled = true
            // Só executa JavaScript entregue pelo Kotlin: nada de rede, arquivos, conteúdo ou armazenamento.
            settings.blockNetworkLoads = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.domStorageEnabled = false
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.safeBrowsingEnabled = false
            // Sem tela, mas com o renderer em prioridade normal: senão o Android o põe nos núcleos lentos.
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    pronta.countDown()
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    // Sem tratar, o Android mata o app junto com o renderer.
                    LocalLogger.error("Renderer do motor de JS morreu (crash=${detail.didCrash()})", tag = "MotorJs")
                    morto = true
                    terminar(Result.failure(IllegalStateException("renderer da WebView morreu")))
                    if (webView === view) webView = null
                    runCatching { view.destroy() }
                    return true
                }
            }
            loadDataWithBaseURL(null, "<!DOCTYPE html><html><body></body></html>", "text/html", "utf-8", null)
        }
    }

    companion object {
        /** Cria e espera a página vazia carregar. Nunca na thread principal (ela é quem cria). */
        fun criar(context: Context): ContextoDaWebView {
            val ctx = ContextoDaWebView()
            val pronta = CountDownLatch(1)
            val erro = AtomicReference<Throwable?>()
            ctx.principal.post {
                try {
                    ctx.montar(context, pronta)
                } catch (t: Throwable) {
                    erro.set(t)
                    pronta.countDown()
                }
            }
            if (!pronta.await(MotorJsDaWebView.TEMPO_PARA_CRIAR_MS, TimeUnit.MILLISECONDS)) {
                ctx.descartar()
                throw TimeoutException("WebView do motor de JS não carregou")
            }
            erro.get()?.let {
                ctx.descartar()
                throw IllegalStateException("WebView do motor de JS: ${it.message}", it)
            }
            return ctx
        }
    }
}
