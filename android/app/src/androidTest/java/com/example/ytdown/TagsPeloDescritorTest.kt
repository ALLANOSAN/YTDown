package com.example.ytdown

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import com.example.ytdown.core.artwork.PythonMetadataBridge
import com.example.ytdown.core.media.TagsPeloDescritor
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * [TagsPeloDescritor] no SAF de verdade (a pasta Music/YTDown concedida).
 *
 * Teste de unidade nao alcanca o ContentResolver nem o Python; aqui se prova
 * no aparelho que completar o artista do album pelo descritor da o MESMO
 * arquivo que o caminho antigo (copia -> Mutagen -> copia de volta) e nao
 * deixa nenhum arquivo no cache — o motivo de existir.
 *
 * Usa uma faixa da amostra em /data/local/tmp/ytbench, numa pasta oculta
 * `.ytbench` com `.nomedia` apagada no fim. Rodar a mao com am instrument
 * (connectedAndroidTest desinstala o app).
 */
class TagsPeloDescritorTest {

    companion object {
        private const val ORIGEM = "/data/local/tmp/ytbench"
        private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
        private val resolver get() = ctx.contentResolver
        private var pasta: Uri? = null
        private lateinit var trabalho: File

        @JvmStatic
        @BeforeClass
        fun preparar() {
            PythonBridge.initializePython(ctx)
            trabalho = File(ctx.filesDir, "teste_descritor").apply { deleteRecursively(); mkdirs() }
            val arvore = resolver.persistedUriPermissions
                .first { it.isWritePermission && it.uri.toString().contains("YTDown") }.uri
            val raiz = DocumentsContract.buildDocumentUriUsingTree(arvore, DocumentsContract.getTreeDocumentId(arvore))
            pasta = DocumentsContract.createDocument(resolver, raiz, DocumentsContract.Document.MIME_TYPE_DIR, ".ytbench")
            DocumentsContract.createDocument(resolver, pasta!!, "application/octet-stream", ".nomedia")
        }

        @JvmStatic
        @AfterClass
        fun limpar() {
            pasta?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            trabalho.deleteRecursively()
        }

        private fun shellBytes(cmd: String): ByteArray {
            val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
            return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
        }
    }

    private val tags = TagsPeloDescritor(ctx, PythonMetadataBridge())
    private fun metadata() = Python.getInstance().getModule("metadata")

    /** Uma faixa real da amostra com o artista do album apagado (o caso das 275). */
    private fun faixaSemArtistaDoAlbum(): ByteArray {
        val nome = String(shellBytes("ls $ORIGEM")).lines().first { it.trim().endsWith(".m4a") }.trim()
        val local = File(trabalho, "base.m4a").apply { writeBytes(shellBytes("cat $ORIGEM/$nome")) }
        val mp4 = Python.getInstance().getModule("mutagen.mp4").callAttr("MP4", local.absolutePath)
        mp4.callAttr("pop", "aART", null)
        mp4.callAttr("save")
        return local.readBytes()
    }

    private fun criarNoSaf(nome: String, bytes: ByteArray): Uri {
        val doc = DocumentsContract.createDocument(resolver, pasta!!, "audio/mp4", nome)!!
        resolver.openOutputStream(doc, "wt")!!.use { it.write(bytes) }
        return doc
    }

    private fun lerDoSaf(uri: Uri) = resolver.openInputStream(uri)!!.use { it.readBytes() }

    @Test
    fun completa_pelo_descritor_com_o_mesmo_resultado_e_sem_copia_no_cache() = runBlocking {
        val original = faixaSemArtistaDoAlbum()
        val uri = criarNoSaf("a.m4a", original)

        // O que o caminho antigo produz, num arquivo local.
        val referencia = File(trabalho, "referencia.m4a").apply { writeBytes(original) }
        val r = JSONObject(metadata().callAttr("completar_artista_do_album", referencia.absolutePath).toString())
        assertTrue("o caminho antigo tinha que mudar o arquivo: $r", r.optBoolean("changed"))

        val noCacheAntes = ctx.cacheDir.listFiles()!!.map { it.name }.toSet()
        val mudou = tags.completarArtistaDoAlbum(uri)
        val noCacheDepois = ctx.cacheDir.listFiles()!!.map { it.name }.toSet()

        assertEquals(true, mudou)
        assertArrayEquals("o arquivo SAF tem que ficar igual ao do caminho antigo", referencia.readBytes(), lerDoSaf(uri))
        assertEquals("nenhuma copia pode ficar no cache", noCacheAntes, noCacheDepois)

        // Segunda vez: ja tem o artista do album, nao muda nada.
        val bytes = lerDoSaf(uri)
        assertEquals(false, tags.completarArtistaDoAlbum(uri))
        assertArrayEquals(bytes, lerDoSaf(uri))
    }

    @Test
    fun m4a_com_ID3_colado_nao_vai_pelo_descritor() = runBlocking {
        // Cabecalho ID3v2.3 de 100 bytes colado na frente: so a copia sabe recortar.
        val id3 = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, 100) + ByteArray(100)
        val uri = criarNoSaf("colado.m4a", id3 + faixaSemArtistaDoAlbum())
        val antes = lerDoSaf(uri)

        assertNull(tags.completarArtistaDoAlbum(uri))
        assertArrayEquals(antes, lerDoSaf(uri))
    }
}
