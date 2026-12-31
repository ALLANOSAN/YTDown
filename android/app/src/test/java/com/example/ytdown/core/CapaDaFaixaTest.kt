package com.example.ytdown.core

import com.example.ytdown.core.artwork.CapaDaFaixa
import com.example.ytdown.core.artwork.capa
import com.example.ytdown.core.domain.DownloadItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapaDaFaixaTest {

    private fun item(exportado: String? = null, saida: String = "", capa: String? = null, tipo: Int = 0) =
        DownloadItemEntity(
            id = "1", url = "", title = "t", outputPath = saida, status = "completed", progress = 1.0,
            exportedPath = exportado, albumArtPath = capa, type = tipo,
        )

    @Test
    fun `le do arquivo que o usuario ouve e guarda o cache como plano B`() {
        val capa = item(exportado = "content://musica", saida = "/pasta", capa = "/cache/a.jpg").capa()

        assertEquals(CapaDaFaixa("content://musica", "/cache/a.jpg", null), capa)
    }

    @Test
    fun `sem cache ainda tem o arquivo`() {
        assertEquals("/m/a.mp3", item(saida = "/m/a.mp3").capa()?.audio)
    }

    @Test
    fun `video usa so o cache e sem nada nao ha capa`() {
        assertNull(item(saida = "/m/v.mp4", capa = "/c.jpg", tipo = 1).capa()?.audio)
        assertNull(item().capa())
    }
}
