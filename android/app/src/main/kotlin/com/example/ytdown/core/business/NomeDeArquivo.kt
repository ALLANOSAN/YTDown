package com.example.ytdown.core.business

import com.example.ytdown.utils.FileNameSanitizer
import com.example.ytdown.utils.MetadataUtils

/**
 * Nome de arquivo de uma faixa: "Artista - Titulo".
 *
 * O nome antigo era "artista - album - titulo" montado sem filtrar
 * sentinela, e o titulo do YouTube ja trazia "Artista - " na frente. No
 * aparelho isso deu "null - YTDown - Petra - Creed.m4a" e "Petra - Beyond
 * Belief - Petra - Love.m4a" — e o parser de nome, na reimportacao, lia o
 * lixo de volta como artista e album.
 */
object NomeDeArquivo {

    /** Folga abaixo do limite de 255 bytes do FAT/ext4 para sufixo e extensao em UTF-8. */
    const val TAMANHO_MAXIMO = 120

    fun canonico(artista: String?, titulo: String?): String {
        val doArtista = semSentinela(artista)
        // Pedacos "YTDown", "null" e o proprio artista saem do titulo: sao
        // o rastro do nome antigo, nao parte da musica.
        val pedacos = MetadataUtils.cleanFilenameTitle(titulo.orEmpty())
            .split(" - ")
            .map { it.trim() }
            .filter { semSentinela(it).isNotEmpty() && !mesmoNome(it, doArtista) }
        val doTitulo = pedacos.joinToString(" - ")

        val nome = listOf(doArtista, doTitulo).filter { it.isNotEmpty() }.joinToString(" - ")
        return FileNameSanitizer.safeFileName(nome).take(TAMANHO_MAXIMO).trim()
    }

    /**
     * "base.ext" ou, se ja existe outro arquivo assim na pasta, "base (2).ext",
     * "base (3).ext"... Renomear por cima apagaria a outra faixa. A comparacao
     * ignora caixa porque o armazenamento compartilhado do Android tambem ignora.
     */
    fun livre(base: String, ext: String, ocupados: Set<String>): String {
        val tomados = ocupados.map { it.lowercase() }.toSet()
        val pontoExt = if (ext.isBlank()) "" else ".$ext"
        var n = 1
        while (true) {
            val candidato = if (n == 1) "$base$pontoExt" else "$base ($n)$pontoExt"
            if (candidato.lowercase() !in tomados) return candidato
            n++
        }
    }

    // "null" sai explicito: o org.json do Android le `artist: null` como texto.
    private fun semSentinela(valor: String?): String {
        val limpo = MetadataUtils.sanitizeArtist(valor)
        return if (limpo.equals("null", ignoreCase = true)) "" else limpo
    }

    private fun mesmoNome(a: String, b: String): Boolean =
        b.isNotEmpty() && MetadataUtils.normalizeForMatch(a.trim()) == MetadataUtils.normalizeForMatch(b.trim())
}
