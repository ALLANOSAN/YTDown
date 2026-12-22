package com.example.ytdown.utils

/**
 * Transforma texto arbitrário em nome de arquivo seguro.
 *
 * O título vem cru do YouTube e `File(pasta, nome)` NÃO colapsa "..": um título
 * "../../../../DCIM/pwned" escapava da pasta de destino. No banco ele segue cru.
 */
object FileNameSanitizer {

    /** Separadores de caminho e caracteres que MediaStore/SAF/FAT rejeitam. */
    private val invalidChars = Regex("[\\\\/:*?\"<>|\\r\\n\\t]")

    /** Nome sem separador de caminho, ou "" quando nada sobra (".", "..", "/") e o chamador usa seu fallback. */
    fun safeFileName(raw: String): String {
        val collapsed = raw.replace(invalidChars, "_").replace(Regex("\\s+"), " ").trim()
        // Só pontos/underscores/espaço (inclusive vazio) não é nome de arquivo
        return if (collapsed.all { it == '.' || it == '_' || it.isWhitespace() }) "" else collapsed
    }
}
