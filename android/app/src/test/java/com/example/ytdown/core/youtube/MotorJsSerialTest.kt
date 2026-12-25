package com.example.ytdown.core.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * A ponte que o Python chama (thread de fundo, bloqueante): um script por vez, com tempo-limite.
 * Dois downloads em paralelo resolvem desafios ao mesmo tempo; o contexto de JS é um só.
 */
class MotorJsSerialTest {

    /** Contexto falso: responde [resposta] (ou nunca, se null) numa thread própria, como a WebView. */
    private class ContextoFalso(
        private val resposta: ((String) -> Result<String?>)?,
        private val demoraMs: Long = 0,
    ) : ContextoJs {
        val ativos = AtomicInteger()
        val maximo = AtomicInteger()
        var descartado = false
        val scripts = mutableListOf<String>()
        private val pool = Executors.newCachedThreadPool()

        override fun avaliar(script: String, aoTerminar: (Result<String?>) -> Unit) {
            synchronized(scripts) { scripts += script }
            val r = resposta ?: return
            pool.execute {
                maximo.accumulateAndGet(ativos.incrementAndGet(), ::maxOf)
                Thread.sleep(demoraMs)
                ativos.decrementAndGet()
                aoTerminar(r(script))
            }
        }

        override fun descartar() {
            descartado = true
        }
    }

    private fun ok(saida: String): (String) -> Result<String?> =
        { Result.success(ProtocoloDoBotGuard.GSON.toJson("""{"ok":true,"saida":${ProtocoloDoBotGuard.GSON.toJson(saida)}}""")) }

    private fun motor(vararg contextos: ContextoFalso, tempoMs: Long = 2_000, principal: Boolean = false): Pair<MotorJsSerial, AtomicInteger> {
        val criados = AtomicInteger()
        val m = MotorJsSerial(
            fabrica = { contextos[criados.getAndIncrement()] },
            tempoLimiteMs = tempoMs,
            esperaMaximaMs = tempoMs * 3,
            naThreadPrincipal = { principal },
        )
        return m to criados
    }

    @Test
    fun `devolve o que o script imprimiu e reaproveita o contexto`() {
        val ctx = ContextoFalso(ok("""{"type":"result"}"""))
        val (m, criados) = motor(ctx)
        assertEquals("""{"type":"result"}""", m.avaliar("console.log(1)"))
        assertEquals("""{"type":"result"}""", m.avaliar("console.log(2)"))
        assertEquals(1, criados.get())
        assertTrue(ctx.scripts.first().contains("console.log(1)"))
    }

    @Test
    fun `tempo esgotado descarta o contexto e o proximo pedido cria outro`() {
        val travado = ContextoFalso(resposta = null)
        val bom = ContextoFalso(ok("x"))
        val (m, criados) = motor(travado, bom, tempoMs = 200)
        val inicio = System.nanoTime()
        try {
            m.avaliar("while(true){}")
            fail("devia estourar")
        } catch (e: TimeoutException) {
            // esperado: o Python vê a exceção e cai no QuickJS
        }
        assertTrue("demorou demais", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - inicio) < 1_500)
        assertTrue(travado.descartado)
        assertEquals("x", m.avaliar("1"))
        assertEquals(2, criados.get())
    }

    @Test
    fun `dois pedidos ao mesmo tempo passam um de cada vez`() {
        val ctx = ContextoFalso(ok("x"), demoraMs = 100)
        val (m, _) = motor(ctx)
        val pool = Executors.newFixedThreadPool(2)
        val largada = CountDownLatch(1)
        val futuros = (1..2).map { pool.submit<String> { largada.await(); m.avaliar("$it") } }
        largada.countDown()
        futuros.forEach { assertEquals("x", it.get(5, TimeUnit.SECONDS)) }
        assertEquals(1, ctx.maximo.get())
        pool.shutdown()
    }

    @Test
    fun `erro do javascript falha o pedido mas mantem o contexto`() {
        val ctx = ContextoFalso({ Result.success(ProtocoloDoBotGuard.GSON.toJson("""{"ok":false,"erro":"TypeError"}""")) })
        val (m, criados) = motor(ctx, ctx)
        assertFalha { m.avaliar("x") }
        assertFalha { m.avaliar("x") }
        assertEquals(1, criados.get())
        assertTrue(!ctx.descartado)
    }

    @Test
    fun `contexto quebrado (renderer morto) e descartado`() {
        val morto = ContextoFalso({ Result.failure(IllegalStateException("renderer morreu")) })
        val bom = ContextoFalso(ok("y"))
        val (m, _) = motor(morto, bom)
        assertFalha { m.avaliar("x") }
        assertTrue(morto.descartado)
        assertEquals("y", m.avaliar("x"))
    }

    @Test
    fun `fabrica que falha nao prende o motor`() {
        val bom = ContextoFalso(ok("z"))
        var primeira = true
        val m = MotorJsSerial(
            fabrica = { if (primeira) { primeira = false; throw IllegalStateException("sem WebView") } else bom },
            tempoLimiteMs = 1_000,
            esperaMaximaMs = 1_000,
            naThreadPrincipal = { false },
        )
        assertFalha { m.avaliar("x") }
        assertEquals("z", m.avaliar("x"))
    }

    @Test
    fun `recusa a thread principal (a WebView responde nela e travaria)`() {
        val (m, criados) = motor(ContextoFalso(ok("x")), principal = true)
        assertFalha { m.avaliar("x") }
        assertEquals(0, criados.get())
    }

    private fun assertFalha(bloco: () -> Unit) {
        try {
            bloco()
            fail("devia falhar")
        } catch (e: Exception) {
            // esperado
        }
    }
}
