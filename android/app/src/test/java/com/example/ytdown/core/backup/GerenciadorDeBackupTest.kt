package com.example.ytdown.core.backup

import androidx.room.Room
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.persistence.AppDatabase
import com.example.ytdown.core.infrastructure.persistence.entities.FavoriteEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistTrackEntity
import com.example.ytdown.core.infrastructure.persistence.entities.SearchHistoryEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class GerenciadorDeBackupTest {

    private fun abrirBanco(): AppDatabase =
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    private fun download(
        id: String,
        status: String = "completed",
        progress: Double = 1.0,
    ) = DownloadItemEntity(
        id = id,
        url = "https://youtu.be/$id",
        title = "Titulo $id",
        outputPath = "/Music/$id",
        status = status,
        progress = progress,
        artist = "Artista $id",
        album = "Album $id",
        createdAt = 1000L,
        format = "m4a",
        quality = "140",
        type = 0,
    )

    @Test
    fun `exporta todas as tabelas e importa num banco vazio`() = runTest {
        val origem = abrirBanco()
        val destino = abrirBanco()
        try {
            val dDao = origem.downloadDao()
            val lDao = origem.libraryDao()
            dDao.upsert(download("d1"))
            dDao.upsert(download("d2", status = "pending", progress = 0.0))
            lDao.insertPlaylist(PlaylistEntity("pl1", "Minha lista", "descrição", null, createdAt = 500L))
            lDao.addTrackToPlaylist(PlaylistTrackEntity("pl1", "d1", 0, addedAt = 600L))
            lDao.insertFavorite(
                FavoriteEntity("f1", "Fav", "https://thumb", "https://youtu.be/d1", "audio", createdAt = 700L)
            )
            lDao.insertSearchQuery(SearchHistoryEntity(query = "lofi", createdAt = 800L))

            val exportado = GerenciadorDeBackup(origem).exportarJson(agora = 999L)
            assertEquals(
                ContagensDeBackup(downloads = 2, playlists = 1, faixasDePlaylist = 1, favoritos = 1, historicoDeBusca = 1),
                exportado.contagens,
            )
            assertTrue(exportado.json.contains("\"exportadoEm\": 999"))

            val resultado = GerenciadorDeBackup(destino).importarJson(exportado.json)
            assertTrue(resultado is ResultadoDaImportacao.Importado)
            val contagens = (resultado as ResultadoDaImportacao.Importado).contagens
            assertEquals(
                ContagensDeBackup(downloads = 2, playlists = 1, faixasDePlaylist = 1, favoritos = 1, historicoDeBusca = 1),
                contagens,
            )

            val destDownloadDao = destino.downloadDao()
            val destLibraryDao = destino.libraryDao()
            assertEquals(download("d1"), destDownloadDao.getById("d1"))
            assertEquals(download("d2", status = "pending", progress = 0.0), destDownloadDao.getById("d2"))
            assertEquals(listOf("Minha lista"), destLibraryDao.getAllPlaylistsSync().map { it.name })
            assertEquals("descrição", destLibraryDao.getAllPlaylistsSync().single().description)
            assertEquals(
                listOf("pl1" to "d1"),
                destLibraryDao.getAllPlaylistTracksSync().map { it.playlistId to it.trackId },
            )
            assertEquals(
                listOf("Fav" to "https://youtu.be/d1"),
                destLibraryDao.getAllFavoritesSync().map { it.title to it.url },
            )
            assertEquals(
                listOf("lofi" to 800L),
                destLibraryDao.getAllSearchHistorySync().map { it.query to it.createdAt },
            )

            // Importar de novo o mesmo backup não duplica nada.
            val repetida = GerenciadorDeBackup(destino).importarJson(exportado.json)
            assertTrue(repetida is ResultadoDaImportacao.Importado)
            assertEquals(ContagensDeBackup(), (repetida as ResultadoDaImportacao.Importado).contagens)
            assertEquals(2, destDownloadDao.getAllDownloadsSync().size)
            assertEquals(1, destLibraryDao.getAllPlaylistsSync().size)
            assertEquals(1, destLibraryDao.getAllPlaylistTracksSync().size)
            assertEquals(1, destLibraryDao.getAllFavoritesSync().size)
            assertEquals(1, destLibraryDao.getAllSearchHistorySync().size)
        } finally {
            origem.close()
            destino.close()
        }
    }

    @Test
    fun `importacao mescla sem apagar nem sobrescrever o que ja existe`() = runTest {
        val banco = abrirBanco()
        try {
            val dDao = banco.downloadDao()
            val lDao = banco.libraryDao()
            dDao.upsert(download("d1").copy(title = "Titulo local"))
            lDao.insertPlaylist(PlaylistEntity("pl1", "Playlist local", null, null, createdAt = 1L))
            lDao.addTrackToPlaylist(PlaylistTrackEntity("pl1", "d1", 0, addedAt = 1L))
            lDao.insertFavorite(
                FavoriteEntity("f1", "Fav local", null, "https://youtu.be/d1", "audio", createdAt = 1L)
            )
            lDao.insertSearchQuery(SearchHistoryEntity(query = "lofi", createdAt = 10L))

            val backup = BackupDados(
                exportadoEm = 123L,
                downloads = listOf(download("d1"), download("d2")),
                playlists = listOf(
                    PlaylistEntity("pl1", "Playlist backup", null, null, 2L),
                    PlaylistEntity("pl2", "Playlist nova", null, null, 3L),
                ),
                faixasDePlaylist = listOf(
                    PlaylistTrackEntity("pl1", "d1", 0, addedAt = 2L),
                    PlaylistTrackEntity("pl2", "d2", 0, addedAt = 3L),
                ),
                favoritos = listOf(
                    FavoriteEntity("f1", "Fav backup", null, "https://youtu.be/d1", "audio", 2L),
                    FavoriteEntity("f2", "Fav novo", null, "https://youtu.be/d2", "audio", 3L),
                ),
                historicoDeBusca = listOf(
                    HistoricoDeBuscaBackup("lofi", 99L),
                    HistoricoDeBuscaBackup("nova busca", 20L),
                ),
            )

            val resultado = GerenciadorDeBackup(banco).importar(backup)
            assertTrue(resultado is ResultadoDaImportacao.Importado)
            assertEquals(
                ContagensDeBackup(downloads = 1, playlists = 1, faixasDePlaylist = 1, favoritos = 1, historicoDeBusca = 1),
                (resultado as ResultadoDaImportacao.Importado).contagens,
            )

            assertEquals("Titulo local", dDao.getById("d1")?.title)
            assertEquals("Titulo d2", dDao.getById("d2")?.title)
            assertEquals(
                listOf("Playlist local", "Playlist nova"),
                lDao.getAllPlaylistsSync().map { it.name },
            )
            assertEquals(
                listOf("pl1" to "d1", "pl2" to "d2"),
                lDao.getAllPlaylistTracksSync().map { it.playlistId to it.trackId },
            )
            assertEquals(
                listOf("Fav local", "Fav novo"),
                lDao.getAllFavoritesSync().map { it.title },
            )
            assertEquals(
                listOf("lofi" to 10L, "nova busca" to 20L),
                lDao.getAllSearchHistorySync().map { it.query to it.createdAt },
            )
        } finally {
            banco.close()
        }
    }

    @Test
    fun `faixa orfa no backup e ignorada sem crashar e sem violar foreign key`() = runTest {
        val banco = abrirBanco()
        try {
            val backup = BackupDados(
                downloads = listOf(download("d1")),
                playlists = listOf(PlaylistEntity("pl1", "Lista", null, null, 1L)),
                faixasDePlaylist = listOf(
                    PlaylistTrackEntity("pl1", "d1", position = 0),
                    PlaylistTrackEntity("pl1", "download-ausente", position = 1),
                ),
            )

            val resultado = GerenciadorDeBackup(banco).importarJson(BackupJson.serializar(backup))

            assertTrue(resultado is ResultadoDaImportacao.Importado)
            val contagens = (resultado as ResultadoDaImportacao.Importado).contagens
            assertEquals(1, contagens.downloads)
            assertEquals(1, contagens.playlists)
            assertEquals(1, contagens.faixasDePlaylist)
            assertEquals(1, contagens.faixasIgnoradas)
            assertEquals(
                listOf("pl1" to "d1"),
                banco.libraryDao().getAllPlaylistTracksSync().map { it.playlistId to it.trackId },
            )
        } finally {
            banco.close()
        }
    }

    @Test
    fun `downloading importado vira pending e exportacao normaliza`() = runTest {
        val banco = abrirBanco()
        try {
            val backup = BackupDados(
                downloads = listOf(download("travado", status = "downloading", progress = 0.6))
            )

            val resultado = GerenciadorDeBackup(banco).importar(backup)

            assertTrue(resultado is ResultadoDaImportacao.Importado)
            val salvo = banco.downloadDao().getById("travado")
            assertEquals("pending", salvo?.status)
            assertEquals(0.0, salvo?.progress ?: -1.0, 0.0)

            banco.downloadDao().upsert(download("baixando", status = "downloading", progress = 0.3))
            val exportado = GerenciadorDeBackup(banco).exportarJson()
            val lido = BackupJson.ler(exportado.json)
            assertTrue(lido is ResultadoDaLeituraDoBackup.Valido)
            val itemExportado = (lido as ResultadoDaLeituraDoBackup.Valido).dados.downloads.single { it.id == "baixando" }
            assertEquals("pending", itemExportado.status)
            assertEquals(0.0, itemExportado.progress, 0.0)
        } finally {
            banco.close()
        }
    }

    @Test
    fun `json invalido e versao desconhecida nao alteram o banco`() = runTest {
        val banco = abrirBanco()
        try {
            val gerenciador = GerenciadorDeBackup(banco)

            val invalido = gerenciador.importarJson("isto não é backup")
            assertTrue(invalido is ResultadoDaImportacao.Invalido)
            assertTrue((invalido as ResultadoDaImportacao.Invalido).mensagem.isNotBlank())

            val versao = gerenciador.importarJson("""{"versao":42,"downloads":[]}""")
            assertTrue(versao is ResultadoDaImportacao.Invalido)
            assertTrue((versao as ResultadoDaImportacao.Invalido).mensagem.contains("42"))

            assertTrue(banco.downloadDao().getAllDownloadsSync().isEmpty())
            assertTrue(banco.libraryDao().getAllFavoritesSync().isEmpty())
        } finally {
            banco.close()
        }
    }
}
