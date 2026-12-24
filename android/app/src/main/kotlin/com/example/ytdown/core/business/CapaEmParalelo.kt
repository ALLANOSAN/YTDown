package com.example.ytdown.core.business

import com.example.ytdown.utils.LocalLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * Capa/foto do lote buscada AO LADO do enfileiramento, nunca na frente dele.
 *
 * Antes o lote só entrava na fila depois da busca (~1,5 s medido no aparelho em 24/12/2026).
 * Agora quem enfileira pergunta [jaPronta] (não suspende): se a capa já chegou vai no item;
 * se não, os itens saem sem ela e [gravarQuandoChegar] preenche os que ainda não terminaram.
 * O worker relê a capa logo antes de chamar o download (depois do PO token), então mesmo o item
 * já reservado a usa se ela chegou a tempo; se chegou depois, o EnriquecimentoWorker busca a sua.
 */
class CapaEmParalelo(scope: CoroutineScope, buscar: suspend () -> String?) {
    private val pedido: Deferred<String?> = scope.async {
        try {
            buscar()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Sem capa não é erro do download: o enriquecimento tenta de novo depois.
            LocalLogger.debug("Capa do lote falhou: ${e.message}", tag = TAG)
            null
        }
    }

    /** A capa, se a busca já terminou; null se ainda está a caminho (sem esperar). */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun jaPronta(): String? = if (pedido.isCompleted && !pedido.isCancelled) pedido.getCompleted() else null

    /** Quando a capa chegar, entrega [ids] e a URL a [gravar]; sem capa (ou sem ids) não faz nada. */
    fun gravarQuandoChegar(scope: CoroutineScope, ids: List<String>, gravar: suspend (List<String>, String) -> Unit): Job? {
        if (ids.isEmpty()) return null
        return scope.launch {
            val url = pedido.await() ?: return@launch
            try {
                gravar(ids, url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LocalLogger.error("Falha ao gravar a capa do lote: ${e.message}", e, TAG)
            }
        }
    }

    private companion object {
        const val TAG = "CapaEmParalelo"
    }
}
