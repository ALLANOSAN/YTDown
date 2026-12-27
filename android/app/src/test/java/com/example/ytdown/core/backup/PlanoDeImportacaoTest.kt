package com.example.ytdown.core.backup

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.persistence.entities.FavoriteEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistTrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanoDeImportacaoTest {

    private fun download(
        id: String,
        title: String = "titulo $id",
        status: String = "completed",
        progress: Double = 1.0,
        createdAt: Long = 100L,
    ) = DownloadItemEntity(
        id = id,
        url = "https://youtu.be/$id",
        title = title,
        outputPath = "/Music/$id",
        status = status,
        progress = progress,
        createdAt = createdAt,
    )

    private fun playlist(id: String, name: String = "playlist $id") = PlaylistEntity(
        id = id,
        name = name,
        description = null,
        thumbnail = null,
        createdAt = 200L,
    )

    private fun favorite(id: String, title: String = "favorito $id") = FavoriteEntity(
        id = id,
        title = title,
        thumbnail = null,
        url = "https://youtu.be/$id",
        type = "audio",
        createdAt = 300L,
    )

    @Test
    fun `mescla so o que falta e nao sobrescreve existentes`() {
        val estado = EstadoAtualDoBanco(
            idsDeDownloads = setOf("existente"),
            idsDePlaylists = setOf("pl-existente"),
            idsDeFavoritos = setOf("fav-existente"),
            consultasDeHistorico = setOf("busca-existente"),
            chavesDeFaixas = setOf("pl-existente" to "existente"),
        )
        val backup = BackupDados(
            downloads = listOf(
                download("existente", title = "nao pode sobrescrever"),
                download("novo"),
                download("novo", title = "duplicado no backup"),
                download("baixando", status = "downloading", progress = 0.75),
            ),
            playlists = listOf(
                playlist("pl-existente", name = "nao pode sobrescrever"),
                playlist("pl-nova"),
                playlist("pl-nova", name = "duplicada no backup"),
            ),
            favoritos = listOf(
                favorite("fav-existente", title = "nao pode sobrescrever"),
                favorite("fav-novo"),
                favorite("fav-novo", title = "duplicado no backup"),
            ),
            historicoDeBusca = listOf(
                HistoricoDeBuscaBackup("busca-existente", 1L),
                HistoricoDeBuscaBackup("busca-nova", 2L),
                HistoricoDeBuscaBackup("busca-nova", 3L),
            ),
            faixasDePlaylist = listOf(
                PlaylistTrackEntity("pl-nova", "novo", position = 0),
                PlaylistTrackEntity("pl-nova", "baixando", position = 1),
                PlaylistTrackEntity("pl-nova", "novo", position = 2),
                PlaylistTrackEntity("pl-existente", "existente", position = 0),
            ),
        )

        val plano = CalculadoraDeImportacao.calcular(backup, estado)

        assertEquals(listOf("novo", "baixando"), plano.downloads.map { it.id })
        assertEquals("titulo novo", plano.downloads.single { it.id == "novo" }.title)
        assertFalse(plano.downloads.any { it.id == "existente" })
        assertEquals(listOf("pl-nova"), plano.playlists.map { it.id })
        assertEquals("playlist pl-nova", plano.playlists.single().name)
        assertEquals(listOf("fav-novo"), plano.favoritos.map { it.id })
        assertEquals("favorito fav-novo", plano.favoritos.single().title)
        assertEquals(listOf("busca-nova"), plano.historicoDeBusca.map { it.query })
        assertEquals(2L, plano.historicoDeBusca.single().createdAt)
        assertEquals(
            listOf("pl-nova" to "novo", "pl-nova" to "baixando"),
            plano.faixasDePlaylist.map { it.playlistId to it.trackId },
        )
        assertEquals(0, plano.faixasIgnoradas)
        assertFalse(plano.estaVazio)
    }

    @Test
    fun `baixando vira pending com progresso zerado`() {
        val backup = BackupDados(
            downloads = listOf(
                download("travado", status = "downloading", progress = 0.9),
                download("concluido", status = "completed", progress = 1.0),
                download("na-fila", status = "queued", progress = 0.0),
            )
        )

        val plano = CalculadoraDeImportacao.calcular(backup, EstadoAtualDoBanco())

        val travado = plano.downloads.single { it.id == "travado" }
        assertEquals("pending", travado.status)
        assertEquals(0.0, travado.progress, 0.0)
        assertEquals("completed", plano.downloads.single { it.id == "concluido" }.status)
        assertEquals("queued", plano.downloads.single { it.id == "na-fila" }.status)
    }

    @Test
    fun `faixa orfa sem download ou playlist e pulada sem derrubar as validas`() {
        val backup = BackupDados(
            downloads = listOf(download("d1")),
            playlists = listOf(playlist("pl1")),
            faixasDePlaylist = listOf(
                PlaylistTrackEntity("pl1", "d1", position = 0),
                PlaylistTrackEntity("pl1", "sumiu", position = 1),
                PlaylistTrackEntity("pl-sumiu", "d1", position = 2),
            ),
        )

        val plano = CalculadoraDeImportacao.calcular(backup, EstadoAtualDoBanco())

        assertEquals(listOf("pl1" to "d1"), plano.faixasDePlaylist.map { it.playlistId to it.trackId })
        assertEquals(2, plano.faixasIgnoradas)
    }

    @Test
    fun `faixa que aponta para item ja existente nao e contada como orfa`() {
        val estado = EstadoAtualDoBanco(
            idsDeDownloads = setOf("d-existente"),
            idsDePlaylists = setOf("pl-existente"),
        )
        val backup = BackupDados(
            faixasDePlaylist = listOf(PlaylistTrackEntity("pl-existente", "d-existente", position = 0))
        )

        val plano = CalculadoraDeImportacao.calcular(backup, estado)

        assertEquals(listOf("pl-existente" to "d-existente"), plano.faixasDePlaylist.map { it.playlistId to it.trackId })
        assertEquals(0, plano.faixasIgnoradas)
    }

    @Test
    fun `backup igual ao banco gera plano vazio`() {
        val estado = EstadoAtualDoBanco(
            idsDeDownloads = setOf("d1"),
            idsDePlaylists = setOf("pl1"),
            idsDeFavoritos = setOf("f1"),
            consultasDeHistorico = setOf("busca"),
            chavesDeFaixas = setOf("pl1" to "d1"),
        )
        val backup = BackupDados(
            downloads = listOf(download("d1")),
            playlists = listOf(playlist("pl1")),
            favoritos = listOf(favorite("f1")),
            historicoDeBusca = listOf(HistoricoDeBuscaBackup("busca", 1L)),
            faixasDePlaylist = listOf(PlaylistTrackEntity("pl1", "d1", position = 0)),
        )

        val plano = CalculadoraDeImportacao.calcular(backup, estado)

        assertTrue(plano.estaVazio)
        assertEquals(0, plano.faixasIgnoradas)
    }
}
