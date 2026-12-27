package com.example.ytdown.core.backup

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.persistence.entities.FavoriteEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistTrackEntity
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupJsonTest {

    private val amostra = BackupDados(
        versao = BACKUP_VERSAO_ATUAL,
        exportadoEm = 1_700_000_000_000L,
        favoritos = listOf(
            FavoriteEntity(
                id = "fav1",
                title = "Música",
                thumbnail = null,
                url = "https://youtu.be/abc",
                type = "audio",
                createdAt = 10L,
            )
        ),
        playlists = listOf(
            PlaylistEntity(
                id = "pl1",
                name = "Favoritas",
                description = null,
                thumbnail = "https://img/pl1.jpg",
                createdAt = 20L,
            )
        ),
        faixasDePlaylist = listOf(
            PlaylistTrackEntity(playlistId = "pl1", trackId = "d1", position = 0, addedAt = 30L)
        ),
        historicoDeBusca = listOf(HistoricoDeBuscaBackup(query = "lofi", createdAt = 40L)),
        downloads = listOf(
            DownloadItemEntity(
                id = "d1",
                url = "https://youtu.be/abc",
                title = "Música",
                outputPath = "/Music/a.m4a",
                status = "completed",
                progress = 1.0,
                artist = "Artista",
                album = "Álbum",
                createdAt = 50L,
                albumArtPath = "/art/a.jpg",
                artistArtPath = null,
                format = "m4a",
                quality = "140",
                type = 0,
                exportedPath = "content://media/1",
                artworkUrl = "https://art/a.jpg",
            )
        ),
    )

    @Test
    fun `round-trip preserva todas as tabelas`() {
        val json = BackupJson.serializar(amostra)

        val lido = BackupJson.ler(json)

        assertTrue("deveria ler o backup: $lido", lido is ResultadoDaLeituraDoBackup.Valido)
        assertEquals(amostra, (lido as ResultadoDaLeituraDoBackup.Valido).dados)
    }

    @Test
    fun `json e versionado legivel e sem campos nulos`() {
        val json = BackupJson.serializar(amostra)

        listOf(
            "\"versao\"",
            "\"exportadoEm\"",
            "\"favoritos\"",
            "\"playlists\"",
            "\"faixasDePlaylist\"",
            "\"historicoDeBusca\"",
            "\"downloads\"",
        ).forEach { chave ->
            assertTrue("faltou a chave $chave no JSON:\n$json", json.contains(chave))
        }
        assertTrue("esperado JSON indentado", json.contains("\n  \""))
        assertFalse("campo nulo não deve aparecer", json.contains("null"))
        assertTrue("acentos devem ficar legíveis", json.contains("Música"))
    }

    @Test
    fun `json invalido vira erro amigavel sem lancar`() {
        val entradas = listOf(
            "",
            "   ",
            "isso não é json",
            "{\"versao\":1,",
            "[1,2,3]",
            "null",
            "{\"exportadoEm\":1}",
            "{\"versao\":\"1\"}",
            "{\"versao\":1.5}",
            "{\"versao\":1,\"downloads\":\"nao-e-lista\"}",
        )

        entradas.forEach { entrada ->
            val resultado = BackupJson.ler(entrada)

            assertTrue("deveria recusar: $entrada", resultado is ResultadoDaLeituraDoBackup.Invalido)
            val mensagem = (resultado as ResultadoDaLeituraDoBackup.Invalido).mensagem
            assertTrue("mensagem vazia para: $entrada", mensagem.isNotBlank())
        }
    }

    @Test
    fun `versao desconhecida e recusada com mensagem clara`() {
        val resultado = BackupJson.ler("""{"versao": 99, "favoritos": []}""")

        assertTrue(resultado is ResultadoDaLeituraDoBackup.Invalido)
        val mensagem = (resultado as ResultadoDaLeituraDoBackup.Invalido).mensagem
        assertTrue(mensagem, mensagem.contains("99"))
        assertTrue(mensagem, mensagem.contains("versão", ignoreCase = true))
    }

    @Test
    fun `entrada sem campo obrigatorio e recusada sem crashar`() {
        val resultado = BackupJson.ler(
            """{"versao": 1, "downloads": [{"id": "d1", "url": "https://youtu.be/x"}]}"""
        )

        assertTrue(resultado is ResultadoDaLeituraDoBackup.Invalido)
        val mensagem = (resultado as ResultadoDaLeituraDoBackup.Invalido).mensagem
        assertTrue(mensagem, mensagem.contains("downloads.title"))
    }

    @Test
    fun `nome sugerido segue o padrao ytdown-backup-AAAAMMDD-HHmm json`() {
        val instante = Instant.parse("2026-12-27T14:30:00Z").toEpochMilli()

        val nome = BackupJson.nomeDeArquivo(instante, ZoneId.of("UTC"))

        assertEquals("ytdown-backup-20261227-1430.json", nome)
    }
}
