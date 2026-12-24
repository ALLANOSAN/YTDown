package com.example.ytdown.core.infrastructure.persistence

import androidx.room.Room
import com.example.ytdown.core.business.DownloadRepository
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.StorageResolver
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A capa do lote chega depois do enfileiramento (CapaEmParalelo). Entra em item sem capa que ainda
 * não terminou: o que já está baixando relê a capa antes de chamar o download. E a reserva do
 * próximo da fila não pode regravar a linha inteira por cima de uma capa que acabou de chegar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class DownloadDaoCapaTardiaTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: DownloadDao

    private fun item(id: String, status: String, artworkUrl: String? = null) = DownloadItemEntity(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "titulo $id",
        outputPath = "/Music",
        status = status,
        progress = 0.0,
        createdAt = 1000,
        artworkUrl = artworkUrl,
    )

    @Before
    fun abreBancoEmMemoria() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.downloadDao()
    }

    @After
    fun fechaBanco() = db.close()

    @Test
    fun `capa tardia entra nos itens do lote sem capa que ainda nao terminaram`() = runTest {
        dao.upsert(item("pendente", "pending"))
        dao.upsert(item("baixando", "downloading"))
        dao.upsert(item("com-capa", "pending", artworkUrl = "https://capa/manual.jpg"))
        dao.upsert(item("concluido", "completed"))
        dao.upsert(item("falhou", "failed"))
        dao.upsert(item("de-outro-lote", "pending"))

        val alterados = dao.preencherCapaDosPendentes(
            listOf("pendente", "baixando", "com-capa", "concluido", "falhou"),
            "https://capa/lote.jpg",
        )

        assertEquals(2, alterados)
        assertEquals("https://capa/lote.jpg", dao.getById("pendente")?.artworkUrl)
        assertEquals("https://capa/lote.jpg", dao.getById("baixando")?.artworkUrl)
        assertEquals("https://capa/manual.jpg", dao.getById("com-capa")?.artworkUrl)
        assertNull(dao.getById("concluido")?.artworkUrl)
        assertNull(dao.getById("falhou")?.artworkUrl)
        assertNull(dao.getById("de-outro-lote")?.artworkUrl)
    }

    @Test
    fun `reserva nao apaga a capa que chegou entre ler e marcar`() = runTest {
        dao.upsert(item("a", "pending"))
        // A capa chega logo depois de a reserva ler a linha: antes, a linha lida (sem capa) era
        // regravada inteira com status "downloading" e a capa virava null.
        val daoComCorrida = object : DownloadDao by dao {
            override suspend fun getNextPending(): DownloadItemEntity? =
                dao.getNextPending()?.also { dao.preencherCapaDosPendentes(listOf(it.id), "https://capa/lote.jpg") }
        }
        val repo = DownloadRepository(daoComCorrida, StorageResolver(RuntimeEnvironment.getApplication()))

        val reservado = repo.reservarProximo()

        assertEquals("downloading", reservado?.status)
        assertEquals("https://capa/lote.jpg", reservado?.artworkUrl)
        assertEquals("https://capa/lote.jpg", dao.getById("a")?.artworkUrl)
        assertNull("o mesmo item não sai duas vezes", repo.reservarProximo())
    }

    @Test
    fun `reserva so marca item que ainda esta na fila`() = runTest {
        dao.upsert(item("a", "completed"))
        dao.upsert(item("b", "queued"))

        assertEquals(0, dao.marcarBaixandoSeNaFila("a"))
        assertEquals("completed", dao.getById("a")?.status)
        assertEquals(1, dao.marcarBaixandoSeNaFila("b"))
        assertEquals("downloading", dao.getById("b")?.status)
    }

    @Test
    fun `capa atual le o banco e ignora capa vazia`() = runTest {
        val repo = DownloadRepository(dao, StorageResolver(RuntimeEnvironment.getApplication()))
        dao.upsert(item("sem", "downloading", artworkUrl = ""))
        dao.upsert(item("com", "downloading", artworkUrl = "https://capa/lote.jpg"))

        assertNull(repo.capaAtual("sem"))
        assertNull(repo.capaAtual("nao-existe"))
        assertEquals("https://capa/lote.jpg", repo.capaAtual("com"))
    }
}
