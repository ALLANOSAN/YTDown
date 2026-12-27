package com.example.ytdown.core.media

import java.io.InputStream

/**
 * Formato de um arquivo de audio lido do CONTEUDO, nao do nome. A copia de um `content://` nao tem
 * extensao confiavel: o chute "mp3" colou ID3 em m4a e quebrou 19 arquivos. O `audio/mpeg` do
 * MediaStore para esses arquivos tambem mente.
 */
object CabecalhoDeAudio {

    /**
     * Inicio da leitura. Um ID3 maior que isso (capa enorme) e lido ate o fim, porque o
     * tamanho esta no header: cortar antes esconde o m4a que vem atras da tag.
     */
    const val BYTES_PARA_LER = 512 * 1024

    /** Teto para um header ID3 que mente (28 bits = ~256 MB) sem alocar a memoria dele. */
    private const val TAG_ID3_MAX = 16 * 1024 * 1024

    /** Onde comeca o MP4 escondido atras de uma tag ID3, ou nulo sem esse estrago. Quem chama corta. */
    fun inicioDoMp4(cabecalho: ByteArray): Int? = fimDaTagId3(cabecalho)?.takeIf { ehMp4(cabecalho, it) }

    /** Le o inicio do [stream]: [bytes], ou mais se o ID3 dele passa disso (ver [BYTES_PARA_LER]). */
    fun lerInicio(stream: InputStream, bytes: Int = BYTES_PARA_LER): ByteArray {
        val cabecalho = ByteArray(bytes)
        var lidos = lerBloco(stream, cabecalho, 0, bytes)
        val fim = if (lidos >= 10) fimDaTagId3(cabecalho) else null
        // O `ftyp` do m4a estragado comeca no fim da tag: sem 8 bytes depois dele o teste
        // nao fecha e o arquivo vira "mp3" de novo.
        val alvo = if (fim != null && fim + 8 > lidos) fim + 8 else lidos
        if (alvo > lidos) {
            // ponytail: teto para um header ID3 que mente (28 bits = ~256 MB); acima disso so o que ja tem.
            val maior = ByteArray(minOf(alvo, TAG_ID3_MAX))
            System.arraycopy(cabecalho, 0, maior, 0, lidos)
            lidos += lerBloco(stream, maior, lidos, maior.size - lidos)
            return maior.copyOf(lidos)
        }
        return cabecalho.copyOf(lidos)
    }

    private fun lerBloco(stream: InputStream, buffer: ByteArray, inicio: Int, quantidade: Int): Int {
        var lidos = 0
        while (lidos < quantidade) {
            val n = stream.read(buffer, inicio + lidos, quantidade - lidos)
            if (n < 0) break
            lidos += n
        }
        return lidos
    }

    /** "m4a", "mp3" ou nulo — so os formatos que o metadata.py grava. */
    fun extensao(cabecalho: ByteArray): String? {
        if (ehMp4(cabecalho, 0)) return "m4a"
        val fimDaTag = fimDaTagId3(cabecalho)
        if (fimDaTag != null) return if (ehMp4(cabecalho, fimDaTag)) "m4a" else "mp3"
        return if (ehFrameMp3(cabecalho, 0)) "mp3" else null
    }

    private fun fimDaTagId3(b: ByteArray): Int? {
        if (b.size < 10 || String(b, 0, 3, Charsets.ISO_8859_1) != "ID3") return null
        val tamanho = ((b[6].toInt() and 0x7f) shl 21) or ((b[7].toInt() and 0x7f) shl 14) or
            ((b[8].toInt() and 0x7f) shl 7) or (b[9].toInt() and 0x7f)
        val rodape = if (b[5].toInt() and 0x10 != 0) 10 else 0
        return 10 + tamanho + rodape
    }

    private fun ehMp4(b: ByteArray, inicio: Int): Boolean =
        inicio + 8 <= b.size && String(b, inicio + 4, 4, Charsets.ISO_8859_1) == "ftyp"

    private fun ehFrameMp3(b: ByteArray, inicio: Int): Boolean =
        inicio + 2 <= b.size && b[inicio] == 0xFF.toByte() && (b[inicio + 1].toInt() and 0xE0) == 0xE0
}
