package com.example.ytdown.core.infrastructure.persistence

import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

/**
 * A tabela `songs` so recebia escrita: a Biblioteca le `downloads`, e o
 * `LibraryRepository.songs` nao tinha chamador. No aparelho ela juntou 834
 * linhas apontando para `cache/enrich_*.m4a` (arquivos temporarios que ja
 * nao existem), com artistas que a biblioteca ja tinha corrigido ("David
 * Carvalho", "null"). Dado velho que ninguem le so confunde quem investiga.
 */
class TabelaSongsRemovidaTest {

    @Test
    fun `migracao 4 para 5 apaga a tabela songs`() {
        val migracao = AppDatabase.ALL_MIGRATIONS.firstOrNull { it.startVersion == 4 }
        assertNotNull("falta a migracao a partir da versao 4", migracao)
        val db = mock(SupportSQLiteDatabase::class.java)

        migracao!!.migrate(db)

        verify(db).execSQL("DROP TABLE IF EXISTS `songs`")
    }

    @Test
    fun `schema da versao atual nao tem mais a tabela songs`() {
        var dir = File("").absoluteFile
        var schema: File? = null
        repeat(4) {
            val candidato = File(dir, "schemas/${AppDatabase::class.java.name}/$DB_VERSION.json")
            if (schema == null && candidato.isFile) schema = candidato
            dir = dir.parentFile ?: return@repeat
        }
        assertNotNull("schema $DB_VERSION.json nao exportado", schema)
        assertFalse(schema!!.readText().contains("\"tableName\": \"songs\""))
    }
}
