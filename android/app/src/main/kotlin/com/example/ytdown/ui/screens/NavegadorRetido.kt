package com.example.ytdown.ui.screens

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.example.ytdown.providers.browserProvider

/**
 * O WebView do navegador, vivo enquanto a Activity vive. Criado na tela, morria a cada troca
 * de aba e levava o historico; aqui a tela o empresta ([emprestar]) e devolve ([guardar]).
 */
class NavegadorRetido(private val context: Context) {
    /** A tela atualiza voltar/avancar por aqui enquanto esta visivel. */
    var aoMudarHistorico: () -> Unit = {}

    private var criado: WebView? = null

    val webView: WebView
        get() = criado ?: criar().also { criado = it }

    /** O WebView pronto para entrar numa AndroidView, solto do pai anterior. */
    fun emprestar(): WebView = webView.also { view ->
        (view.parent as? ViewGroup)?.removeView(view)
        view.onResume()
    }

    /** A tela saiu: pausa as midias da pagina, senao um video do YouTube tocaria por cima do player. */
    fun guardar() {
        val view = criado ?: return
        view.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){m.pause()})", null)
        view.onPause()
        (view.parent as? ViewGroup)?.removeView(view)
        aoMudarHistorico = {}
    }

    fun destruir() {
        criado?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        criado = null
    }

    private fun criar(): WebView = WebView(context).apply {
        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                browserProvider.setLoading(true)
                browserProvider.setInitialLoad(false)
                url?.let { browserProvider.setUrl(it) }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                browserProvider.setLoading(false)
                url?.let { browserProvider.setUrl(it) }
                aoMudarHistorico()
            }

            // O YouTube mobile troca de URL por pushState, sem onPageFinished; so este callback dispara.
            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!isReload && url != null) browserProvider.setUrl(url)
                aoMudarHistorico()
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                browserProvider.setProgress(newProgress / 100.0)
            }
        }
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        loadUrl(browserProvider.state.value.currentUrl)
    }
}

/** Um [NavegadorRetido] por Activity, destruido junto com ela. */
@Composable
fun rememberNavegadorRetido(): NavegadorRetido {
    val context = LocalContext.current
    val navegador = remember(context) { NavegadorRetido(context) }
    DisposableEffect(navegador) { onDispose { navegador.destruir() } }
    return navegador
}
