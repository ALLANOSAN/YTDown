package com.example.ytdown.core.youtube

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import com.example.ytdown.utils.LocalLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Uma WebView escondida (sem tela, rede bloqueada) que roda a VM do BotGuard e cunha PO tokens.
 * Toda a rede (Create, GenerateIT) é feita pelo Kotlin; a página só executa JavaScript.
 *
 * Fica viva entre downloads: cunhar com ela pronta leva milissegundos. Use [criar] e [fechar].
 */
class MinterDoBotGuard private constructor(
    private val webView: WebView,
    private val ponte: Ponte,
) : MinterDePoToken {
    /** Prazo do integrity token que o GenerateIT devolveu, em segundos (null = não veio). */
    override var segundosDoIntegrity: Long? = null
        private set

    @Volatile
    override var fechado = false
        private set

    /** Cunha um token para o identificador (visitorData → GVS; videoId → player). */
    override suspend fun cunhar(identificador: String): String {
        val bytes = ProtocoloDoBotGuard.uint8ArrayJs(identificador.toByteArray(Charsets.UTF_8))
        val lista = chamar("ytdownCunhar", bytes)
        return ProtocoloDoBotGuard.base64DeBytesJs(lista) ?: throw IllegalStateException("BotGuard devolveu token vazio")
    }

    override suspend fun fechar() {
        if (fechado) return
        fechado = true
        ponte.falharTodos("minter fechado")
        withContext(NonCancellable + Dispatchers.Main) {
            webView.removeJavascriptInterface(NOME_DA_PONTE)
            webView.loadUrl("about:blank")
            webView.destroy()
        }
    }

    private suspend fun chamar(funcao: String, vararg argumentosJs: String): String {
        check(!fechado) { "minter fechado" }
        val (id, resposta) = ponte.novaChamada()
        val script = "$funcao(${(listOf(ProtocoloDoBotGuard.GSON.toJson(id)) + argumentosJs).joinToString(",")})"
        try {
            withContext(Dispatchers.Main) { webView.evaluateJavascript(script, null) }
            return resposta.await()
        } finally {
            ponte.esquecer(id)
        }
    }

    /** A página fala com o Kotlin só por estes métodos; eles chegam na thread do JavaBridge. */
    class Ponte {
        private val seq = AtomicLong()
        private val pendentes = ConcurrentHashMap<String, CompletableDeferred<String>>()
        val paginaPronta = CompletableDeferred<Unit>()

        fun novaChamada(): Pair<String, CompletableDeferred<String>> {
            val id = "c${seq.incrementAndGet()}"
            return id to CompletableDeferred<String>().also { pendentes[id] = it }
        }

        fun esquecer(id: String) {
            pendentes.remove(id)
        }

        fun falharTodos(motivo: String) {
            val erro = IllegalStateException(motivo)
            paginaPronta.completeExceptionally(erro)
            pendentes.values.forEach { it.completeExceptionally(erro) }
            pendentes.clear()
        }

        @JavascriptInterface
        fun pronta() {
            paginaPronta.complete(Unit)
        }

        @JavascriptInterface
        fun resultado(id: String, valor: String) {
            pendentes[id]?.complete(valor)
        }

        @JavascriptInterface
        fun erro(id: String, mensagem: String) {
            pendentes[id]?.completeExceptionally(IllegalStateException("BotGuard: ${mensagem.take(300)}"))
        }
    }

    companion object {
        private const val NOME_DA_PONTE = "YTDownBotGuard"
        private const val TAG = "PoToken"

        /**
         * Monta a WebView e roda o protocolo até o integrity token: Create → VM + snapshot → GenerateIT.
         * [http] faz os POST/GET (fica fora daqui para a WebView nunca tocar a rede).
         */
        suspend fun criar(context: Context, http: HttpDoBotGuard): MinterDoBotGuard {
            val ponte = Ponte()
            // Cancelado logo depois de criar na Main, o withContext lança e a WebView ficava sem destroy.
            val criada = AtomicReference<WebView?>()
            val webView = try {
                withContext(Dispatchers.Main) { novaWebView(context.applicationContext, ponte).also { criada.set(it) } }
            } catch (t: Throwable) {
                criada.get()?.let { MinterDoBotGuard(it, ponte).fechar() }
                throw t
            }
            val minter = MinterDoBotGuard(webView, ponte)
            try {
                ponte.paginaPronta.await()

                val desafio = ProtocoloDoBotGuard.lerDesafio(
                    http.postar(ProtocoloDoBotGuard.URL_CREATE, ProtocoloDoBotGuard.CORPO_DO_CREATE),
                ) ?: throw IllegalStateException("Create: desafio ilegível")
                // A VM às vezes vem só como URL (nunca vista até 24/12/2026, mas o formato prevê).
                val scriptBaixado = if (desafio.script == null) baixarVm(desafio.scriptUrl, http) else null
                val botguardResponse = minter.chamar("ytdownRodarBotGuard", desafio.paraJs(scriptBaixado))

                val integrity = ProtocoloDoBotGuard.lerIntegrityToken(
                    http.postar(ProtocoloDoBotGuard.URL_GENERATE_IT, ProtocoloDoBotGuard.corpoDoGenerateIt(botguardResponse)),
                ) ?: throw IllegalStateException("GenerateIT: integrity token ilegível")
                minter.chamar("ytdownDefinirIntegrity", ProtocoloDoBotGuard.uint8ArrayJs(integrity.bytes))
                minter.segundosDoIntegrity = integrity.segundos
                LocalLogger.debug("BotGuard pronto; integrity vale ${integrity.segundos} s", tag = TAG)
                return minter
            } catch (t: Throwable) {
                minter.fechar()
                throw t
            }
        }

        private suspend fun baixarVm(url: String?, http: HttpDoBotGuard): String {
            val completa = url?.let { if (it.startsWith("//")) "https:$it" else it }
                ?: throw IllegalStateException("Create: sem VM nem URL da VM")
            val host = android.net.Uri.parse(completa).host.orEmpty()
            require(completa.startsWith("https://") && (host == "www.google.com" || host.endsWith(".youtube.com"))) {
                "URL da VM fora do Google: $host"
            }
            return http.baixar(completa)
        }

        @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
        private fun novaWebView(context: Context, ponte: Ponte): WebView = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.userAgentString = ProtocoloDoBotGuard.USER_AGENT
            // A página não busca nada: a VM vem pelo Kotlin. Também sem arquivos nem conteúdo local.
            settings.blockNetworkLoads = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.safeBrowsingEnabled = false
            addJavascriptInterface(ponte, NOME_DA_PONTE)
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    // Exceção solta na VM: as chamadas pendentes nunca seriam respondidas.
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR && m.message().contains("Uncaught")) {
                        ponte.falharTodos("JS: ${m.message().take(200)} (${m.lineNumber()})")
                    }
                    return true
                }
            }
            // Origem https://www.youtube.com: o BotGuard confere o domínio da página.
            loadDataWithBaseURL("https://www.youtube.com", PAGINA, "text/html", "utf-8", null)
        }

        /**
         * A página: só funções nossas. Cada chamada recebe um id e responde por `resultado`/`erro`.
         * O token é cunhado pedindo a função de cunhar a `webPoSignalOutput[0]` com o integrity token
         * a cada vez, porque a VM pode trocar essa saída durante a sessão.
         */
        private val PAGINA = """
            <!DOCTYPE html><html><head><meta charset="utf-8"><script>
            var ytdown = { saida: null, integrity: null };
            var ponte = window.$NOME_DA_PONTE;
            function ytdownOk(id, valor) { ponte.resultado(id, String(valor)); }
            function ytdownFalha(id, e) { ponte.erro(id, String((e && e.stack) || e)); }
            function ytdownEsperar(ms, motivo) {
              return new Promise(function (_, rejeitar) { setTimeout(function () { rejeitar(new Error(motivo)); }, ms); });
            }
            async function ytdownRodarBotGuard(id, dados) {
              try {
                var script = dados.interpreterJavascript.privateDoNotAccessOrElseSafeScriptWrappedValue;
                if (!script) throw new Error('VM do BotGuard ausente');
                new Function(script)();
                var vm = window[dados.globalName];
                if (!vm || typeof vm.a !== 'function') throw new Error('VM do BotGuard não carregou');
                var funcoes = new Promise(function (pronto) {
                  vm.a(dados.program, function (snapshotAssincrono) { pronto(snapshotAssincrono); },
                       true, undefined, function () {}, [[], []]);
                });
                var snapshot = await Promise.race([funcoes, ytdownEsperar(10000, 'VM não entregou o snapshot')]);
                if (typeof snapshot !== 'function') throw new Error('snapshot não é função');
                var saida = [];
                var resposta = await Promise.race([
                  new Promise(function (pronto) { snapshot(pronto, [undefined, undefined, saida, undefined]); }),
                  ytdownEsperar(10000, 'snapshot sem resposta')
                ]);
                ytdown.saida = saida;
                ytdownOk(id, resposta);
              } catch (e) { ytdownFalha(id, e); }
            }
            async function ytdownDefinirIntegrity(id, bytes) {
              try {
                ytdown.integrity = bytes;
                await ytdownFuncaoDeCunhar();
                ytdownOk(id, 'ok');
              } catch (e) { ytdownFalha(id, e); }
            }
            async function ytdownFuncaoDeCunhar() {
              var obter = ytdown.saida && ytdown.saida[0];
              if (typeof obter !== 'function') throw new Error('saída do BotGuard sem função de cunhar');
              var cunhar = await obter(ytdown.integrity);
              if (typeof cunhar !== 'function') throw new Error('integrity token recusado pela VM');
              return cunhar;
            }
            async function ytdownCunhar(id, identificador) {
              try {
                var cunhar = await ytdownFuncaoDeCunhar();
                var token = await cunhar(identificador);
                if (!(token instanceof Uint8Array) || token.length === 0) throw new Error('token inválido');
                ytdownOk(id, Array.prototype.join.call(token, ','));
              } catch (e) { ytdownFalha(id, e); }
            }
            ponte.pronta();
            </script></head><body></body></html>
        """.trimIndent()
    }
}

/** Rede do BotGuard, fora da WebView (testável e com timeout próprio). */
interface HttpDoBotGuard {
    /** POST nos endpoints jnn/innertube; lança em HTTP != 2xx. */
    suspend fun postar(url: String, corpo: String, tipo: String = "application/json+protobuf"): String

    /** GET da VM, quando ela não vem embutida no desafio. */
    suspend fun baixar(url: String): String
}
