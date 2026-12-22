package com.example.ytdown.utils

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Fila de tarefas com no máximo [maxConcurrent] rodando ao mesmo tempo. */
class TaskQueue(val maxConcurrent: Int = 3) {
    private val semaphore = Semaphore(maxConcurrent)

    /** Adiciona uma tarefa à fila e aguarda sua execução. */
    suspend fun <T> add(task: suspend () -> T): Deferred<T> = coroutineScope {
        async { semaphore.withPermit { task() } }
    }
}
