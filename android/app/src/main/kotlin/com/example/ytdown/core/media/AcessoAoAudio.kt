package com.example.ytdown.core.media

/**
 * Como o Mutagen chega a um arquivo SAF. DESCRITOR: o do ContentResolver vai direto ao Python
 * (BenchmarkDeTagsSafTest, 40 faixas: ler 40 -> 7 ms, gravar 60 -> 10 ms, sem ~9 MB de copia por
 * faixa). COPIA: o caminho antigo, pelo cache.
 */
enum class AcessoAoAudio {
    DESCRITOR,
    COPIA,
    ;

    companion object {
        /** Bytes do inicio do arquivo que bastam para reconhecer um m4a sadio. */
        const val BYTES_PARA_DECIDIR = 64

        /**
         * So m4a sadio vai pelo descritor. mp3 pela copia (o Mutagen grava ID3 num arquivo aberto sem
         * encolher a tag), m4a com ID3 colado pela copia (e ela que recorta) e, na duvida, copia.
         */
        fun decidir(cabecalho: ByteArray): AcessoAoAudio =
            if (CabecalhoDeAudio.extensao(cabecalho) == "m4a" && CabecalhoDeAudio.inicioDoMp4(cabecalho) == null) {
                DESCRITOR
            } else {
                COPIA
            }
    }
}
