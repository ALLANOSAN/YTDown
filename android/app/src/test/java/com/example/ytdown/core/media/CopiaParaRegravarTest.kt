package com.example.ytdown.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Visto no aparelho (21/12/2026): editar o album das 10 faixas da Rez Band
 * colou uma tag ID3 na frente de cada m4a ("moov atom not found"). A edicao
 * copia o `content://` para o cache e escolhia a extensao pelo texto da URI —
 * sem ponto, caia no padrao "mp3", e o Mutagen gravava ID3 no m4a. O reparo
 * ja decidia pelo conteudo (CabecalhoDeAudio); a edicao manual nao.
 */
class CopiaParaRegravarTest {

    @get:Rule
    val pasta = TemporaryFolder()

    private val m4a = byteArrayOf(0, 0, 0, 0x1c) + "ftypisom".toByteArray() + ByteArray(40) { 7 }

    private fun id3(corpo: Int) = byteArrayOf(
        'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 0, corpo.toByte(),
    ) + ByteArray(corpo) { 1 }

    private fun crua(bytes: ByteArray) = pasta.newFile().apply { writeBytes(bytes) }

    @Test
    fun `m4a vindo de content sem extensao sai m4a`() {
        val copia = CopiaParaRegravar.preparar(crua(m4a), pasta.root)!!
        assertEquals("m4a", copia.extension)
        assertArrayEquals(m4a, copia.readBytes())
    }

    @Test
    fun `m4a com ID3 colado sai m4a e sem o ID3`() {
        val copia = CopiaParaRegravar.preparar(crua(id3(20) + m4a), pasta.root)!!
        assertEquals("m4a", copia.extension)
        assertArrayEquals(m4a, copia.readBytes())
    }

    @Test
    fun `mp3 continua mp3 com a tag`() {
        val mp3 = id3(20) + byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0)
        val copia = CopiaParaRegravar.preparar(crua(mp3), pasta.root)!!
        assertEquals("mp3", copia.extension)
        assertArrayEquals(mp3, copia.readBytes())
    }

    @Test
    fun `formato desconhecido nao vira mp3`() {
        assertNull(CopiaParaRegravar.preparar(crua("OggS0000000000".toByteArray()), pasta.root))
    }

    @Test
    fun `a copia crua nao fica para tras`() {
        val origem = crua(m4a)
        CopiaParaRegravar.preparar(origem, pasta.root)
        assertEquals(false, origem.exists())
    }
}
