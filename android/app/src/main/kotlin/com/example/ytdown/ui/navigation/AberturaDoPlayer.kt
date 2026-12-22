package com.example.ytdown.ui.navigation

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Pedido de mostrar a tela do player vindo de fora da navegacao ("Abrir com
 * YTDown"). Canal e nao evento solto: com o app frio o pedido chega antes de a
 * navegacao existir e fica guardado ate ela ouvir.
 */
object AberturaDoPlayer {
    private val pedidos = Channel<Unit>(Channel.CONFLATED)
    val fluxo = pedidos.receiveAsFlow()

    fun pedir() {
        pedidos.trySend(Unit)
    }
}
