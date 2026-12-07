package com.example.ytdown.core.media

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Quando o arquivo SAF pode ir direto ao Mutagen pelo descritor e quando
 * precisa da copia. Medido no aparelho: pelo descritor ler/gravar tags e
 * 5-6x mais rapido e nao grava ~9 MB de copia por faixa. Na duvida, copia —
 * e o caminho que sabe recortar m4a com ID3 colado e gravar mp3 certo.
 */
class AcessoAoAudioTest {

    private fun syncsafe(n: Int) = byteArrayOf(
        (n shr 21 and 0x7f).toByte(), (n shr 14 and 0x7f).toByte(),
        (n shr 7 and 0x7f).toByte(), (n and 0x7f).toByte(),
    )

    private val ftyp = byteArrayOf(0, 0, 0, 0x1c) + "ftypM4A ".toByteArray() + ByteArray(20)
    private val frameMp3 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0)

    private fun id3(tamanho: Int) =
        "ID3".toByteArray() + byteArrayOf(3, 0, 0) + syncsafe(tamanho) + ByteArray(tamanho)

    @Test
    fun `m4a sadio vai pelo descritor`() {
        assertEquals(AcessoAoAudio.DESCRITOR, AcessoAoAudio.decidir(ftyp))
    }

    @Test
    fun `mp3 vai pela copia`() {
        assertEquals(AcessoAoAudio.COPIA, AcessoAoAudio.decidir(frameMp3))
        assertEquals(AcessoAoAudio.COPIA, AcessoAoAudio.decidir(id3(100) + frameMp3))
    }

    @Test
    fun `m4a com ID3 colado vai pela copia que sabe recortar`() {
        assertEquals(AcessoAoAudio.COPIA, AcessoAoAudio.decidir(id3(6045) + ftyp))
    }

    @Test
    fun `cabecalho curto demais para saber o formato vai pela copia`() {
        // So os primeiros bytes de um m4a com ID3 grande: parece mp3 ou nada.
        assertEquals(AcessoAoAudio.COPIA, AcessoAoAudio.decidir((id3(6045) + ftyp).copyOf(64)))
        assertEquals(AcessoAoAudio.COPIA, AcessoAoAudio.decidir(ByteArray(0)))
    }

    @Test
    fun `formato desconhecido vai pela copia`() {
        assertEquals(AcessoAoAudio.COPIA, AcessoAoAudio.decidir("fLaC".toByteArray() + ByteArray(30)))
    }
}
