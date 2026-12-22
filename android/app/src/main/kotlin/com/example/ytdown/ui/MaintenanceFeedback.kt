package com.example.ytdown.ui

/**
 * Texto das Configurações após uma manutenção. O antigo "0 corrigidos, 0 pulados, 0 falhas" não
 * distinguia biblioteca vazia de tudo-certo de tudo-falhou, e o botão parecia não fazer nada.
 */
object MaintenanceFeedback {
    /**
     * @param semArquivo itens só no SAF (`content://`) ou que sumiram do disco. Não são falha:
     *   contá-los assim dava "626 falharam" e escondia a causa real.
     */
    fun reparo(
        total: Int,
        repaired: Int,
        skipped: Int,
        failed: Int,
        semArquivo: Int = 0,
        semResposta: Int = 0,
        pendentes: Int = 0,
        naoEncontradas: Int = 0,
        semCapa: Int = 0,
        recusadasPeloMusicBrainz: Int = 0,
    ): String {
        if (total == 0) return "Nenhuma música na biblioteca para reparar"

        // A pausa por MusicBrainz fora vem na frente: é o que o usuário precisa saber para rodar de novo
        val prefixo = if (pendentes > 0) "MusicBrainz fora do ar: reparo pausado, $pendentes ficaram para depois · " else ""

        val contadores = listOf(repaired, failed, semArquivo, semResposta, pendentes, naoEncontradas, semCapa, recusadasPeloMusicBrainz)
        if (contadores.all { it == 0 }) return "Nada a fazer: as $skipped músicas já têm tags e capa"
        if (repaired == 0 && failed == 0 && semArquivo == total) {
            return "Nenhum arquivo acessível: $semArquivo itens estão só no SAF ou sumiram do disco"
        }

        val partes = mutableListOf("$repaired de $total reparadas")
        if (skipped > 0) partes += "$skipped já estavam completas"
        if (failed > 0) partes += "$failed falharam"
        if (semArquivo > 0) partes += "$semArquivo sem arquivo"
        if (naoEncontradas > 0) partes += "$naoEncontradas não encontradas no MusicBrainz"
        if (recusadasPeloMusicBrainz > 0) partes += "$recusadasPeloMusicBrainz recusadas pelo MusicBrainz e achadas no Discogs"
        // Sem capa em nenhuma fonte não é "já estava completa"
        if (semCapa > 0) partes += "$semCapa sem capa em nenhuma fonte"
        // Sob rate limit o MusicBrainz responde 503 por minutos: não foram conferidos, rodar mais tarde resolve
        if (semResposta > 0) partes += "$semResposta sem resposta do MusicBrainz (rode de novo mais tarde)"
        return prefixo + partes.joinToString(" · ")
    }

    fun recuperacao(arquivos: Int, capas: Int, falhas: Int): String =
        "Recuperação: $arquivos arquivo(s) consertado(s), $capas capa(s) errada(s) trocada(s)" +
            if (falhas > 0) ", $falhas falha(s)" else ""

    fun erro(tarefa: String, e: Throwable): String =
        "$tarefa falhou: ${e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName}"
}
