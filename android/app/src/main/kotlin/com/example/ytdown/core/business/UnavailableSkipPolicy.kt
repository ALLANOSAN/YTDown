package com.example.ytdown.core.business

/**
 * Filtro de indisponíveis antes de enfileirar (par do probe Python check_availability), sem I/O.
 * URL sem resultado no mapa (probe inconclusivo ou erro transiente) SEMPRE agenda: nunca se descarta
 * vídeo por falta de informação; o worker decide nesses casos.
 */
object UnavailableSkipPolicy {

    data class Particao(
        val agendar: List<PlaylistItem>,
        val ignorados: List<PlaylistItem>,
    )

    fun partir(itens: List<PlaylistItem>, disponibilidade: Map<String, Boolean>): Particao {
        val (ignorados, agendar) = itens.partition { disponibilidade[it.url] == false }
        return Particao(agendar = agendar, ignorados = ignorados)
    }
}
