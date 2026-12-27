package com.example.ytdown.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MensagensDeBackupTest {

    @Test
    fun `exportacao mostra as contagens com singular e plural`() {
        val mensagem = MensagensDeBackup.exportacao(
            ContagensDeBackup(
                downloads = 2,
                playlists = 1,
                faixasDePlaylist = 3,
                favoritos = 1,
                historicoDeBusca = 4,
            )
        )

        assertEquals(
            "Backup exportado: 2 downloads, 1 playlist, 3 faixas, 1 favorito e 4 buscas.",
            mensagem,
        )
    }

    @Test
    fun `importacao cita faixas ignoradas quando houver`() {
        val mensagem = MensagensDeBackup.importacao(
            ContagensDeBackup(
                downloads = 1,
                playlists = 1,
                faixasDePlaylist = 1,
                favoritos = 0,
                historicoDeBusca = 0,
                faixasIgnoradas = 2,
            )
        )

        assertTrue(mensagem, mensagem.startsWith("Backup importado: 1 download, 1 playlist, 1 faixa, 0 favoritos e 0 buscas"))
        assertTrue(mensagem, mensagem.contains("2 faixas ignoradas"))
    }
}
