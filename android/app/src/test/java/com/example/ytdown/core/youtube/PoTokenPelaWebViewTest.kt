package com.example.ytdown.core.youtube

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O tempo-limite conta só o trabalho de quem tem o lock: esperar a vez no mutex não é falha, e a
 * falha de um download não derruba a sessão que outro acabou de montar.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PoTokenPelaWebViewTest {

    private class MinterFalso(private val atrasoDeCunharMs: Long = 0) : MinterDePoToken {
        override var fechado = false
        override val segundosDoIntegrity: Long? = 12 * 3_600L

        override suspend fun cunhar(identificador: String): String {
            delay(atrasoDeCunharMs)
            return "tok-$identificador"
        }

        override suspend fun fechar() {
            fechado = true
        }
    }

    private class MontadorFalso(
        private val atrasoMs: Long,
        private val minters: ArrayDeque<MinterFalso>,
        private val integridade: String? = null,
        private val falhaDeIntegridade: Boolean = false,
    ) : MontadorDeSessao {
        val criados = mutableListOf<MinterFalso>()

        override suspend fun criarMinter(): MinterDePoToken {
            delay(atrasoMs)
            return minters.removeFirst().also { criados += it }
        }

        override suspend fun visitorData(): String = "VD"

        override suspend fun tokenDeIntegridade(visitorData: String): String? {
            if (falhaDeIntegridade) throw IllegalStateException("getPoIntegrityToken fora")
            return integridade
        }
    }

    private fun TestScope.fornecedor(montador: MontadorDeSessao) =
        PoTokenPelaWebView(montador) { testScheduler.currentTime }

    @Test
    fun `quem espera o mutex nao estoura por causa da espera nem derruba a sessao montada`() = runTest {
        // A monta em 14,5 s (12,5 s + GVS 1 s + player 1 s, dentro dos 15 s); B espera isso tudo no
        // mutex e cunha em 1 s: 15,5 s desde que pediu, mas só 1 s de trabalho dele.
        val montador = MontadorFalso(atrasoMs = 12_500, minters = ArrayDeque(listOf(MinterFalso(atrasoDeCunharMs = 1_000))))
        val po = fornecedor(montador)

        val a = async { po.obter("videoA") }
        val b = async { po.obter("videoB") }

        assertEquals("tok-videoA", a.await()?.poTokenPlayer)
        assertEquals("tok-videoB", b.await()?.poTokenPlayer)
        assertEquals(1, montador.criados.size)
        assertFalse("a sessão boa de A continua viva", montador.criados.single().fechado)

        // E não houve pausa: o próximo vídeo cunha na mesma sessão, sem montar outra.
        assertEquals("tok-videoC", po.obter("videoC")?.poTokenPlayer)
        assertEquals(1, montador.criados.size)
    }

    @Test
    fun `o tempo-limite ainda vale para o trabalho de quem tem o lock`() = runTest {
        val montador = MontadorFalso(atrasoMs = 20_000, minters = ArrayDeque(listOf(MinterFalso())))
        val po = fornecedor(montador)

        val inicio = testScheduler.currentTime
        assertNull(po.obter("videoA"))
        assertEquals(PoTokenPelaWebView.TEMPO_MAXIMO_MS, testScheduler.currentTime - inicio)

        // Falhou: pausa, o próximo não espera de novo nem monta outra sessão.
        assertNull(po.obter("videoB"))
        assertEquals(PoTokenPelaWebView.TEMPO_MAXIMO_MS, testScheduler.currentTime - inicio)
    }

    @Test
    fun `falha de quem usou a sessao invalida a sessao que ele usou`() = runTest {
        // GVS sai rápido; o token de player de B trava e B estoura com a sessão que usou.
        val minter = object : MinterDePoToken {
            override var fechado = false
            override val segundosDoIntegrity: Long? = null
            override suspend fun cunhar(identificador: String): String {
                if (identificador == "videoB") CompletableDeferred<Unit>().await()
                return "tok-$identificador"
            }

            override suspend fun fechar() {
                fechado = true
            }
        }
        val montador = object : MontadorDeSessao {
            override suspend fun criarMinter(): MinterDePoToken = minter
            override suspend fun visitorData(): String = "VD"
        }
        val po = fornecedor(montador)

        assertNotNull(po.obter("videoA"))
        assertNull(po.obter("videoB"))
        assertTrue(minter.fechado)
    }

    @Test
    fun `credencial leva o token de integridade Android do visitorData`() = runTest {
        val montador = MontadorFalso(atrasoMs = 0, minters = ArrayDeque(listOf(MinterFalso())), integridade = "INTEGRIDADE123")
        val po = fornecedor(montador)

        val credencial = po.obter("videoA")!!

        assertEquals("INTEGRIDADE123", credencial.poTokenIntegrity)
        assertEquals("tok-VD", credencial.poTokenGvs)
        assertEquals("tok-videoA", credencial.poTokenPlayer)
    }

    @Test
    fun `falha do token de integridade nao derruba a credencial WebPO`() = runTest {
        val minter = MinterFalso()
        val montador = MontadorFalso(atrasoMs = 0, minters = ArrayDeque(listOf(minter)), falhaDeIntegridade = true)
        val po = fornecedor(montador)

        val credencial = po.obter("videoA")!!

        assertNull(credencial.poTokenIntegrity)
        assertEquals("tok-videoA", credencial.poTokenPlayer)
        assertFalse("a sessão WebPO continua viva", minter.fechado)
        assertEquals("tok-videoB", po.obter("videoB")?.poTokenPlayer)
        assertEquals(1, montador.criados.size)
    }

    @Test
    fun `token de integridade lento nao segura a credencial para sempre`() = runTest {
        val minter = MinterFalso()
        val montador = object : MontadorDeSessao {
            override suspend fun criarMinter(): MinterDePoToken = minter
            override suspend fun visitorData(): String = "VD"
            override suspend fun tokenDeIntegridade(visitorData: String): String? =
                CompletableDeferred<String>().await()
        }
        val po = fornecedor(montador)

        val inicio = testScheduler.currentTime
        val credencial = po.obter("videoA")!!

        assertNull(credencial.poTokenIntegrity)
        assertEquals("tok-videoA", credencial.poTokenPlayer)
        assertEquals(PoTokenPelaWebView.TEMPO_DO_TOKEN_DE_INTEGRIDADE_MS, testScheduler.currentTime - inicio)
    }

    @Test
    fun `regra da geracao so invalida a sessao que falhou`() {
        val g = GeracaoDaSessao()
        val primeira = g.nova()
        val segunda = g.nova()

        assertFalse(g.ehAtual(primeira))
        assertTrue(g.ehAtual(segunda))
        assertFalse(g.ehAtual(GeracaoDaSessao.NENHUMA))
    }
}
