package com.example.ytdown.ui

/**
 * Texto que a tela de Configurações mostra depois de uma tarefa de manutenção.
 *
 * A mensagem antiga era "Reparo concluído: 0 corrigidos, 0 pulados, 0 falhas" —
 * não dava para distinguir biblioteca vazia de tudo-já-certo de tudo-falhou,
 * então o botão parecia não fazer nada.
 */
object MaintenanceFeedback {

    /**
     * @param semArquivo itens que o app não alcança: exportados só para SAF
     *   (`content://`) ou cujo arquivo sumiu do disco. Não são falha — contá-los
     *   como tal produzia "626 falharam" e escondia a causa real.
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

        // Pausa por MusicBrainz fora vem na frente: e o que o usuario precisa
        // saber para rodar de novo, e o resto da mensagem e parcial.
        val prefixo = if (pendentes > 0) {
            "MusicBrainz fora do ar: reparo pausado, $pendentes ficaram para depois · "
        } else {
            ""
        }

        if (repaired == 0 && failed == 0 && semArquivo == 0 && semResposta == 0 &&
            pendentes == 0 && naoEncontradas == 0 && semCapa == 0 && recusadasPeloMusicBrainz == 0
        ) {
            return "Nada a fazer: as $skipped músicas já têm tags e capa"
        }
        if (repaired == 0 && failed == 0 && semArquivo == total) {
            return "Nenhum arquivo acessível: $semArquivo itens estão só no SAF " +
                "ou sumiram do disco"
        }

        val partes = mutableListOf("$repaired de $total reparadas")
        if (skipped > 0) partes += "$skipped já estavam completas"
        if (failed > 0) partes += "$failed falharam"
        if (semArquivo > 0) partes += "$semArquivo sem arquivo"
        if (naoEncontradas > 0) partes += "$naoEncontradas não encontradas no MusicBrainz"
        if (recusadasPeloMusicBrainz > 0) {
            partes += "$recusadasPeloMusicBrainz recusadas pelo MusicBrainz e achadas no Discogs"
        }
        // Sem capa em nenhuma fonte nao e "ja estava completa".
        if (semCapa > 0) partes += "$semCapa sem capa em nenhuma fonte"
        // Sob rate limit o MusicBrainz responde 503 por minutos: esses itens
        // nao foram conferidos, e rodar de novo mais tarde resolve.
        if (semResposta > 0) partes += "$semResposta sem resposta do MusicBrainz (rode de novo mais tarde)"
        return prefixo + partes.joinToString(" · ")
    }

    fun recuperacao(arquivos: Int, capas: Int, falhas: Int): String =
        "Recuperação: $arquivos arquivo(s) consertado(s), $capas capa(s) errada(s) trocada(s)" +
            if (falhas > 0) ", $falhas falha(s)" else ""

    fun erro(tarefa: String, e: Throwable): String {
        val detalhe = e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
        return "$tarefa falhou: $detalhe"
    }
}
