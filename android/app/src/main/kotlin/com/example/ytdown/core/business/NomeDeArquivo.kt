package com.example.ytdown.core.business

import com.example.ytdown.utils.FileNameSanitizer
import com.example.ytdown.utils.MetadataUtils

/**
 * Nome de arquivo de uma faixa: "Artista - Titulo". O antigo "artista - album - titulo" sem filtro de
 * sentinela deu "null - YTDown - Petra - Creed.m4a", e a reimportacao lia o lixo como artista e album.
 */
object NomeDeArquivo {

    /** Folga abaixo do limite de 255 bytes do FAT/ext4 para sufixo e extensao em UTF-8. */
    const val TAMANHO_MAXIMO = 120

    fun canonico(artista: String?, titulo: String?): String {
        val doArtista = semSentinela(artista)
        // "YTDown", "null" e o proprio artista saem do titulo: rastro do nome antigo, nao a musica.
        val doTitulo = MetadataUtils.cleanFilenameTitle(titulo.orEmpty())
            .split(" - ")
            .map { it.trim() }
            .filter { semSentinela(it).isNotEmpty() && !mesmoNome(it, doArtista) }
            .joinToString(" - ")
        val nome = listOf(doArtista, doTitulo).filter { it.isNotEmpty() }.joinToString(" - ")
        return FileNameSanitizer.safeFileName(nome).take(TAMANHO_MAXIMO).trim()
    }

    /**
     * "base.ext" ou, se ja existe na pasta, "base (2).ext"...: renomear por cima apagaria a outra faixa.
     * Ignora caixa porque o armazenamento compartilhado do Android tambem ignora.
     */
    fun livre(base: String, ext: String, ocupados: Set<String>): String {
        val tomados = ocupados.map { it.lowercase() }.toSet()
        val pontoExt = if (ext.isBlank()) "" else ".$ext"
        return generateSequence(1) { it + 1 }
            .map { n -> if (n == 1) "$base$pontoExt" else "$base ($n)$pontoExt" }
            .first { it.lowercase() !in tomados }
    }

    // "null" sai explicito: o org.json do Android le `artist: null` como texto.
    private fun semSentinela(valor: String?): String {
        val limpo = MetadataUtils.sanitizeArtist(valor)
        return if (limpo.equals("null", ignoreCase = true)) "" else limpo
    }

    private fun mesmoNome(a: String, b: String): Boolean =
        b.isNotEmpty() && MetadataUtils.normalizeForMatch(a.trim()) == MetadataUtils.normalizeForMatch(b.trim())
}
