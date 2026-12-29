package com.example.ytdown.core.youtube

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** Um lugar para rodar JavaScript: a WebView no app, um falso no teste de JVM. */
interface ContextoJs {
    /** Começa a avaliar [script]; [aoTerminar] recebe o valor do `evaluateJavascript` (ou a falha), uma vez. */
    fun avaliar(script: String, aoTerminar: (Result<String?>) -> Unit)

    /** Solta o contexto (destrói a WebView). Não bloqueia. */
    fun descartar()
}

/**
 * Avalia um script por vez, bloqueando quem chama até o resultado ou o tempo-limite.
 *
 * Quem chama é o Python (Chaquopy), numa thread de fundo, com dois downloads em paralelo. O contexto de
 * JS é um só: a WebView roda o JavaScript numa thread só, então dois scripts ao mesmo tempo só
 * dividiriam a mesma CPU, e o tempo-limite do segundo contaria a espera pelo primeiro.
 *
 * Tempo esgotado ou contexto quebrado (renderer morto): o contexto é descartado e o próximo pedido cria
 * outro. Erro do próprio script não descarta (o contexto está bom; o script é que falhou).
 */
class MotorJsSerial(
    private val fabrica: () -> ContextoJs,
    private val tempoLimiteMs: Long,
    private val esperaMaximaMs: Long,
    private val naThreadPrincipal: () -> Boolean,
) {
    private val vez = Semaphore(1, true)
    private var contexto: ContextoJs? = null // só mexido com a [vez]

    /** O texto que o script imprimiu com console.log. Lança em erro, tempo esgotado ou thread principal. */
    fun avaliar(script: String): String {
        // A WebView responde na thread principal: esperar nela travaria para sempre.
        check(!naThreadPrincipal()) { "motor de JS chamado na thread principal" }
        if (!vez.tryAcquire(esperaMaximaMs, TimeUnit.MILLISECONDS)) {
            throw TimeoutException("motor de JS ocupado por mais de ${esperaMaximaMs / 1000} s")
        }
        try {
            val ctx = contexto ?: fabrica().also { contexto = it }
            val fim = CountDownLatch(1)
            val resposta = AtomicReference<Resposta>()
            ctx.avaliar(ProtocoloDoMotorJs.embrulhar(script)) { r ->
                if (resposta.compareAndSet(null, Resposta(r))) fim.countDown()
            }
            if (!fim.await(tempoLimiteMs, TimeUnit.MILLISECONDS)) {
                descartar(ctx)
                throw TimeoutException("JavaScript passou de ${tempoLimiteMs / 1000} s")
            }
            val valor = resposta.get().resultado.getOrElse { e ->
                descartar(ctx)
                throw IllegalStateException("WebView falhou: ${e.message}", e)
            }
            return ProtocoloDoMotorJs.ler(valor).getOrThrow()
        } finally {
            vez.release()
        }
    }

    /** `Result` e value class: sem identidade estavel para o AtomicReference. */
    private class Resposta(val resultado: Result<String?>)

    private fun descartar(ctx: ContextoJs) {
        contexto = null
        runCatching { ctx.descartar() }
    }
}
