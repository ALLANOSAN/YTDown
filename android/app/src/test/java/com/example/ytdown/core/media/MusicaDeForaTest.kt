package com.example.ytdown.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Abrir com YTDown": musica tocada a partir do gerenciador de arquivos, do
 * WhatsApp etc. Vira um item so para o player — nao entra na biblioteca.
 */
class MusicaDeForaTest {

    private val uri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2FPetra%20-%20Creed.m4a"

    @Test
    fun `titulo e artista da tag do arquivo`() {
        val m = MusicaDeFora.de(uri, nomeDoArquivo = "Petra - Creed.m4a", titulo = "Creed", artista = "Petra", album = "Beyond Belief")

        assertEquals("Creed", m.title)
        assertEquals("Petra", m.artist)
        assertEquals("Beyond Belief", m.album)
        assertEquals(uri, m.exportedPath)
        assertEquals("completed", m.status)
    }

    @Test
    fun `sem tag o titulo e o nome do arquivo sem extensao`() {
        val m = MusicaDeFora.de(uri, nomeDoArquivo = "AUD-20261221-WA0000.mp3", titulo = "Unknown", artista = "Unknown", album = "Unknown")

        assertEquals("AUD-20261221-WA0000", m.title)
        assertEquals("", m.artist)
        assertEquals("", m.album)
    }

    @Test
    fun `sem tag e sem nome ainda tem titulo`() {
        assertEquals("Música", MusicaDeFora.de(uri, nomeDoArquivo = null, titulo = null, artista = null, album = null).title)
    }

    @Test
    fun `file vira caminho de arquivo`() {
        val m = MusicaDeFora.de("file:///storage/emulated/0/Music/Faixa%201.mp3", null, null, null, null)

        assertEquals("/storage/emulated/0/Music/Faixa 1.mp3", m.exportedPath)
        assertEquals("Faixa 1", m.title)
    }

    @Test
    fun `mesmo arquivo da o mesmo id e nao colide com a biblioteca`() {
        val a = MusicaDeFora.de(uri, null, null, null, null)
        val b = MusicaDeFora.de(uri, null, null, null, null)

        assertEquals(a.id, b.id)
        assertTrue(a.id.startsWith("externo:"))
    }

    @Test
    fun `so pedido de abrir audio e aceito`() {
        assertTrue(MusicaDeFora.ehAudio("android.intent.action.VIEW", "audio/mp4", uri))
        assertTrue(MusicaDeFora.ehAudio("android.intent.action.VIEW", "application/ogg", uri))
        assertFalse(MusicaDeFora.ehAudio("android.intent.action.VIEW", "video/mp4", uri))
        assertFalse(MusicaDeFora.ehAudio("android.intent.action.SEND", "audio/mp4", uri))
        assertFalse(MusicaDeFora.ehAudio("android.intent.action.VIEW", "audio/mp4", null))
    }
}
