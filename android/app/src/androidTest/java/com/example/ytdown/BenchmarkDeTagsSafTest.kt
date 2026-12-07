package com.example.ytdown

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * Mesma medicao do [BenchmarkDeTagsTest], mas pelo SAF de verdade: a pasta
 * da biblioteca que o usuario concedeu ao app (Music/YTDown).
 *
 * Pergunta que responde: vale tirar as copias de ida e volta e entregar o
 * descritor do arquivo direto ao Mutagen? Compara o caminho atual do
 * MediaImportProcessor.processarViaSaf com o acesso direto pelo descritor.
 *
 * Seguranca da biblioteca: tudo acontece numa pasta oculta `.ytbench` com
 * `.nomedia` (a varredura do app e o MediaStore a ignoram), criada no inicio e
 * apagada no fim mesmo se o teste falhar. Nenhuma musica do usuario e aberta
 * para escrita.
 *
 * Correcao vem antes da velocidade: para cada arquivo, a gravacao direta tem
 * que produzir os MESMOS bytes que a gravacao atual, e a leitura direta as
 * mesmas tags. Atalho que corrompe arquivo nao conta como ganho.
 *
 * Rodar a mao (nunca connectedAndroidTest, que desinstala o app):
 *   am instrument -w -e class com.example.ytdown.BenchmarkDeTagsSafTest \
 *     com.example.ytdown.native.test/androidx.test.runner.AndroidJUnitRunner
 */
class BenchmarkDeTagsSafTest {

    companion object {
        private const val TAG = "BenchTagsSaf"
        private const val RODADAS = 5
        private const val ORIGEM = "/data/local/tmp/ytbench"
        private const val PASTA = ".ytbench"

        private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
        private val resolver get() = ctx.contentResolver

        private lateinit var originais: File
        private lateinit var cache: File
        private lateinit var capas: File
        private var pastaBench: Uri? = null
        private val documentos = mutableMapOf<String, Uri>()

        @JvmStatic
        @BeforeClass
        fun preparar() {
            val raiz = File(ctx.filesDir, "bench_saf").apply { deleteRecursively(); mkdirs() }
            originais = File(raiz, "originais").apply { mkdirs() }
            cache = File(raiz, "cache").apply { mkdirs() }
            capas = File(raiz, "capas").apply { mkdirs() }

            val lista = shell("ls $ORIGEM").lines().map { it.trim() }.filter { it.endsWith(".m4a") }
            assertTrue("sem arquivos em $ORIGEM", lista.isNotEmpty())
            lista.forEach { File(originais, it).writeBytes(shellBytes("cat $ORIGEM/$it")) }

            // A arvore que o usuario concedeu ao app pelo seletor de pastas.
            val arvore = resolver.persistedUriPermissions
                .firstOrNull { it.isWritePermission && it.uri.toString().contains("YTDown") }
                ?.uri
            requireNotNull(arvore) { "o app nao tem a pasta Music/YTDown concedida" }
            val raizDoc = DocumentsContract.buildDocumentUriUsingTree(arvore, DocumentsContract.getTreeDocumentId(arvore))
            val pasta = DocumentsContract.createDocument(resolver, raizDoc, DocumentsContract.Document.MIME_TYPE_DIR, PASTA)
            requireNotNull(pasta) { "nao criou $PASTA" }
            pastaBench = pasta
            // Primeiro o .nomedia: a varredura do app e o MediaStore pulam a pasta.
            DocumentsContract.createDocument(resolver, pasta, "application/octet-stream", ".nomedia")
            for (nome in lista) {
                val doc = DocumentsContract.createDocument(resolver, pasta, "audio/mp4", nome)
                requireNotNull(doc) { "nao criou $nome" }
                documentos[nome] = doc
            }

            PythonBridge.initializePython(ctx)
        }

        @JvmStatic
        @AfterClass
        fun limpar() {
            pastaBench?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            File(ctx.filesDir, "bench_saf").deleteRecursively()
        }

        private fun shellBytes(cmd: String): ByteArray {
            val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
            return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
        }

        private fun shell(cmd: String) = String(shellBytes(cmd))

        private fun metadata() = Python.getInstance().getModule("metadata")
    }

    private fun nomes() = documentos.keys.sorted()

    /** Volta o documento SAF ao original. Fora do cronometro. */
    private fun restaurar(nome: String) {
        resolver.openOutputStream(documentos.getValue(nome), "wt")!!.use { out ->
            File(originais, nome).inputStream().use { it.copyTo(out) }
        }
    }

    private fun lerBytes(nome: String): ByteArray =
        resolver.openInputStream(documentos.getValue(nome))!!.use { it.readBytes() }

    /** As duas copias de ida do MediaImportProcessor.processarViaSaf. */
    private fun copiarComoOApp(nome: String): File {
        val crua = File(cache, "crua_$nome.bin")
        resolver.openInputStream(documentos.getValue(nome))!!.use { input ->
            crua.outputStream().use { input.copyTo(it) }
        }
        val temp = File(cache, "temp_$nome")
        crua.copyTo(temp, overwrite = true)
        crua.delete()
        return temp
    }

    /** A copia de volta do processarViaSaf. */
    private fun devolverComoOApp(temp: File, nome: String) {
        resolver.openOutputStream(documentos.getValue(nome), "wt")!!.use { output ->
            temp.inputStream().use { it.copyTo(output) }
        }
    }

    /**
     * Le pelo descritor que o ContentResolver abriu, sem copiar. Reabrir pelo
     * caminho /proc/self/fd/N da "Permission denied" (scoped storage) — por
     * isso a funcao de producao recebe o numero do descritor.
     */
    private fun lerPeloDescritor(nome: String, modo: String = "r"): JSONObject =
        resolver.openFileDescriptor(documentos.getValue(nome), modo)!!.use { pfd ->
            JSONObject(metadata().callAttr("read_file_metadata_fd", pfd.fd, nome).toString())
        }

    private fun gravarPeloDescritor(nome: String, capa: String) {
        resolver.openFileDescriptor(documentos.getValue(nome), "rw")!!.use { pfd ->
            val r = JSONObject(
                metadata().callAttr(
                    "rewrite_file_metadata_fd",
                    pfd.fd, nome, "Titulo Bench", "Artista Bench", "Album Bench", capa, null, "1999", "7", "1",
                ).toString()
            )
            check(r.optBoolean("success")) { "gravacao pelo descritor falhou: $r" }
        }
    }

    private fun lerPython(caminho: String): JSONObject =
        JSONObject(metadata().callAttr("read_file_metadata", caminho).toString())

    private fun gravarPython(caminho: String, capa: String) {
        val r = JSONObject(
            metadata().callAttr(
                "rewrite_file_metadata",
                caminho, "Titulo Bench", "Artista Bench", "Album Bench", capa, null, "1999", "7", "1",
            ).toString()
        )
        check(r.optBoolean("success")) { "gravacao falhou: $r" }
    }

    private fun capaDe(nome: String) = File(capas, "$nome.jpg").absolutePath

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class Variante(val nome: String, val grava: Boolean, val medir: (String) -> Unit)

    private val variantes by lazy {
        listOf(
            Variante("leitura_saf_atual", grava = false) { nome ->
                val temp = copiarComoOApp(nome)
                lerPython(temp.absolutePath)
                temp.delete()
            },
            Variante("leitura_saf_direta", grava = false) { nome ->
                lerPeloDescritor(nome)
            },
            // Hipotese: aberto so para leitura, o MediaProvider passa a midia
            // pelo filtro que redige a localizacao (lento); em "rw" nao passa.
            Variante("leitura_saf_direta_rw", grava = false) { nome ->
                lerPeloDescritor(nome, "rw")
            },
            Variante("gravacao_saf_atual", grava = true) { nome ->
                val temp = copiarComoOApp(nome)
                gravarPython(temp.absolutePath, capaDe(nome))
                devolverComoOApp(temp, nome)
                temp.delete()
            },
            Variante("gravacao_saf_direta", grava = true) { nome ->
                gravarPeloDescritor(nome, capaDe(nome))
            },
        )
    }

    @Test
    fun medir() {
        val lista = nomes()
        lista.forEach { restaurar(it) }

        // Capa real de cada faixa, para a gravacao embutir o mesmo que o app embute.
        for (nome in lista) {
            val temp = copiarComoOApp(nome)
            val r = JSONObject(
                metadata().callAttr("extract_embedded_artwork", temp.absolutePath, capaDe(nome)).toString()
            )
            temp.delete()
            check(r.optBoolean("success")) { "sem capa em $nome: $r" }
        }

        // --- Correcao, fora do cronometro ---
        for (nome in lista) {
            val pelaCopia = copiarComoOApp(nome).let { t -> lerPython(t.absolutePath).also { t.delete() } }
            val direto = lerPeloDescritor(nome)
            assertEquals("leitura direta diverge em $nome", pelaCopia.toString(), direto.toString())
            assertEquals("leitura rw diverge em $nome", pelaCopia.toString(), lerPeloDescritor(nome, "rw").toString())

            restaurar(nome)
            variantes.first { it.nome == "gravacao_saf_atual" }.medir(nome)
            val bytesAtual = lerBytes(nome)
            restaurar(nome)
            variantes.first { it.nome == "gravacao_saf_direta" }.medir(nome)
            val bytesDireto = lerBytes(nome)
            assertEquals("gravacao direta gera outro arquivo em $nome", sha(bytesAtual), sha(bytesDireto))
        }
        Log.i(TAG, "correcao_ok arquivos=${lista.size}: leitura igual e gravacao byte a byte igual")

        // --- Aquecimento, descartado ---
        for (v in variantes) for (nome in lista) {
            if (v.grava) restaurar(nome)
            v.medir(nome)
        }

        // --- Medicao ---
        val tempos = variantes.associate { it.nome to mutableListOf<Double>() }
        for (rodada in 0 until RODADAS) {
            val ordem = variantes.indices.map { variantes[(it + rodada) % variantes.size] }
            for (v in ordem) for (nome in lista) {
                if (v.grava) restaurar(nome)
                val inicio = System.nanoTime()
                v.medir(nome)
                tempos.getValue(v.nome).add((System.nanoTime() - inicio) / 1e6)
            }
        }

        val csv = StringBuilder("variante,ms\n")
        for ((nome, ms) in tempos) {
            ms.forEach { csv.append("$nome,%.3f\n".format(java.util.Locale.ROOT, it)) }
            val o = ms.sorted()
            Log.i(
                TAG,
                "%s n=%d mediana=%.1fms p95=%.1fms media=%.1fms".format(
                    nome, o.size, o[o.size / 2], o[(o.size * 95) / 100], o.average(),
                ),
            )
        }
        val saida = File(ctx.getExternalFilesDir(null), "bench_tags_saf.csv")
        saida.writeText(csv.toString())
        Log.i(TAG, "csv=${saida.absolutePath}")
    }
}
