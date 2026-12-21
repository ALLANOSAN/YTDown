package com.example.ytdown.core.media

import java.io.File

/**
 * Prepara a copia de um `content://` para o Mutagen regravar as tags.
 *
 * O metadata.py escolhe o gravador pela extensao, e a URI do MediaStore nao
 * tem nenhuma: a edicao de titulo/artista/album caia no padrao "mp3" e colava
 * ID3 na frente de m4a, deixando o arquivo ilegivel. Aqui a extensao sai do
 * CONTEUDO ([CabecalhoDeAudio]), e um ID3 ja colado num m4a e cortado — editar
 * de novo um arquivo estragado o conserta.
 */
object CopiaParaRegravar {

    /**
     * Devolve a copia com a extensao certa, ou nulo se o formato nao e um que o
     * metadata.py grava (nunca chuta). A [crua] e sempre apagada.
     */
    fun preparar(crua: File, pasta: File): File? {
        try {
            val cabecalho = lerCabecalho(crua)
            val ext = CabecalhoDeAudio.extensao(cabecalho) ?: return null
            val copia = File(pasta, "regravar_${System.nanoTime()}.$ext")
            val inicio = CabecalhoDeAudio.inicioDoMp4(cabecalho) ?: 0
            crua.inputStream().use { entrada ->
                var pular = inicio.toLong()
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

    private fun lerCabecalho(arquivo: File): ByteArray = arquivo.inputStream().use { stream ->
        val buffer = ByteArray(CabecalhoDeAudio.BYTES_PARA_LER)
        var lidos = 0
        while (lidos < buffer.size) {
            val n = stream.read(buffer, lidos, buffer.size - lidos)
            if (n < 0) break
            lidos += n
        }
        buffer.copyOf(lidos)
    }
}
