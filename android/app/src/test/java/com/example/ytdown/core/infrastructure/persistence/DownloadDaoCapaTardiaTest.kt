package com.example.ytdown.core.infrastructure.persistence

import androidx.room.Room
import com.example.ytdown.core.domain.DownloadItemEntity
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
 * A capa do lote chega depois do enfileiramento (CapaEmParalelo). Só pode entrar em item que
 * ainda espera na fila e que não tem capa: o que já está baixando leu a linha antes.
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
    fun `capa tardia entra so nos pendentes do lote sem capa`() = runTest {
        dao.upsert(item("pendente", "pending"))
        dao.upsert(item("baixando", "downloading"))
        dao.upsert(item("com-capa", "pending", artworkUrl = "https://capa/manual.jpg"))
        dao.upsert(item("de-outro-lote", "pending"))

        val alterados = dao.preencherCapaDosPendentes(listOf("pendente", "baixando", "com-capa"), "https://capa/lote.jpg")

        assertEquals(1, alterados)
        assertEquals("https://capa/lote.jpg", dao.getById("pendente")?.artworkUrl)
        assertNull(dao.getById("baixando")?.artworkUrl)
        assertEquals("https://capa/manual.jpg", dao.getById("com-capa")?.artworkUrl)
        assertNull(dao.getById("de-outro-lote")?.artworkUrl)
    }
}
