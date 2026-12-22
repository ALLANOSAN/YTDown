package com.example.ytdown.core.media

import java.io.File

/**
 * Prepara a copia de um `content://` para o Mutagen regravar as tags. A URI do MediaStore nao tem
 * extensao e a edicao caia no "mp3", colando ID3 em m4a; aqui a extensao sai do CONTEUDO e um ID3
 * ja colado num m4a e cortado — editar de novo um arquivo estragado o conserta.
 */
object CopiaParaRegravar {

    /** A copia com a extensao certa, ou nulo se o metadata.py nao grava o formato (nunca chuta). Apaga a [crua]. */
    fun preparar(crua: File, pasta: File): File? {
        try {
            val cabecalho = crua.inputStream().use { CabecalhoDeAudio.lerInicio(it) }
            val ext = CabecalhoDeAudio.extensao(cabecalho) ?: return null
            val copia = File(pasta, "regravar_${System.nanoTime()}.$ext")
            crua.inputStream().use { entrada ->
                var pular = (CabecalhoDeAudio.inicioDoMp4(cabecalho) ?: 0).toLong()
                while (pular > 0) {
                    val pulados = entrada.skip(pular)
                    if (pulados <= 0) break
                    pular -= pulados
                }
                copia.outputStream().use { entrada.copyTo(it) }
            }
            return copia
        } finally {
            crua.delete()
        }
    }
}
