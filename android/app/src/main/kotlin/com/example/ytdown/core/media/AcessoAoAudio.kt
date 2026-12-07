package com.example.ytdown.core.media

/**
 * Como o Mutagen chega a um arquivo SAF (content://).
 *
 * DESCRITOR: o descritor que o ContentResolver abriu vai direto ao Python.
 * Medido no aparelho (BenchmarkDeTagsSafTest, 40 faixas reais): ler tags
 * 40 -> 7 ms e gravar 60 -> 10 ms por faixa, e sem gravar ~9 MB de copia
 * temporaria por faixa. COPIA: o caminho antigo, que copia para o cache.
 */
enum class AcessoAoAudio {
    DESCRITOR,
    COPIA,
    ;

    companion object {
        /** Bytes do inicio do arquivo que bastam para reconhecer um m4a sadio. */
        const val BYTES_PARA_DECIDIR = 64

        /**
         * So m4a sadio vai pelo descritor. mp3 pela copia (o Mutagen grava ID3
         * num arquivo aberto sem encolher a tag), m4a com ID3 colado pela copia
         * (e ela que recorta) e, na duvida, copia.
         */
        fun decidir(cabecalho: ByteArray): AcessoAoAudio {
            val sadio = CabecalhoDeAudio.extensao(cabecalho) == "m4a" &&
                CabecalhoDeAudio.inicioDoMp4(cabecalho) == null
            return if (sadio) DESCRITOR else COPIA
        }
    }
}
