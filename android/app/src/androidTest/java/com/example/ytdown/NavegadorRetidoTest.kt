package com.example.ytdown

import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ytdown.providers.browserProvider
import com.example.ytdown.ui.screens.NavegadorRetido
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O navegador sobrevive a troca de aba.
 *
 * Criado dentro da tela, o WebView morria ao sair da aba Navegador: ao
 * voltar, um WebView novo abria so o ultimo endereco e o historico ate a
 * pesquisa sumia. Aqui a "troca de aba" e o que o Compose faz com a
 * AndroidView: tira o WebView de um pai ([NavegadorRetido.guardar]) e o poe em
 * outro ([NavegadorRetido.emprestar]). Offline: paginas data:, sem YouTube.
 *
 * Rodar a mao com am instrument (connectedAndroidTest desinstala o app).
 */
class NavegadorRetidoTest {

    private val instrumentacao = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentacao.targetContext
    private var navegador: NavegadorRetido? = null

    @After
    fun limpar() {
        instrumentacao.runOnMainSync { navegador?.destruir() }
        browserProvider.reset()
    }

    private fun <T> naThreadPrincipal(bloco: () -> T): T {
        var resultado: T? = null
        instrumentacao.runOnMainSync { resultado = bloco() }
        @Suppress("UNCHECKED_CAST")
        return resultado as T
    }

    private fun esperarAte(descricao: String, condicao: () -> Boolean) {
        val limite = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < limite) {
            if (naThreadPrincipal(condicao)) return
            Thread.sleep(50)
        }
        throw AssertionError("tempo esgotado esperando: $descricao")
    }

    private fun pagina(n: Int) = "data:text/html,<p>pagina $n</p>"

    @Test
    fun trocar_de_aba_mantem_a_pagina_e_o_historico() {
        // Sem rede: a primeira pagina e a que o provider tiver ao criar o WebView.
        browserProvider.setUrl(pagina(1))
        val n = naThreadPrincipal { NavegadorRetido(ctx) }
        navegador = n

        val abaAntes = naThreadPrincipal { FrameLayout(ctx) }
        val primeiro: WebView = naThreadPrincipal { n.emprestar().also { abaAntes.addView(it) } }
        esperarAte("pagina 1 carregar") { primeiro.url == pagina(1) && primeiro.progress == 100 }
        naThreadPrincipal { primeiro.loadUrl(pagina(2)) }
        esperarAte("pagina 2 carregar") { primeiro.url == pagina(2) && primeiro.canGoBack() }

        // Sai da aba: o WebView sai do pai, mas nao morre.
        naThreadPrincipal { n.guardar() }
        assertNull("guardar tem que soltar o WebView do pai", naThreadPrincipal { primeiro.parent })

        // Volta para a aba: o mesmo WebView entra num pai novo sem
        // "The specified child already has a parent".
        val abaDepois = naThreadPrincipal { FrameLayout(ctx) }
        val segundo = naThreadPrincipal { n.emprestar().also { abaDepois.addView(it) } }

        assertSame("a aba tem que receber o mesmo WebView", primeiro, segundo)
        assertEquals(pagina(2), naThreadPrincipal { segundo.url })
        assertTrue("o historico ate a pagina anterior tem que continuar", naThreadPrincipal { segundo.canGoBack() })

        naThreadPrincipal { segundo.goBack() }
        esperarAte("voltar para a pagina 1") { segundo.url == pagina(1) }
    }

    @Test
    fun emprestar_tira_o_webview_de_um_pai_que_sobrou() {
        // Se a tela anterior nao chegou a devolver (ex.: recomposicao no meio),
        // emprestar ainda tem que soltar o WebView do pai velho.
        browserProvider.setUrl(pagina(1))
        val n = naThreadPrincipal { NavegadorRetido(ctx) }
        navegador = n
        val velho = naThreadPrincipal { FrameLayout(ctx) }
        naThreadPrincipal { velho.addView(n.emprestar()) }

        val novo = naThreadPrincipal { FrameLayout(ctx) }
        naThreadPrincipal { novo.addView(n.emprestar()) }

        assertEquals(0, naThreadPrincipal { velho.childCount })
        assertEquals(1, naThreadPrincipal { novo.childCount })
    }
}
