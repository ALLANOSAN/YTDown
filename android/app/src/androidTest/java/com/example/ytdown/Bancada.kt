package com.example.ytdown

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import org.json.JSONObject
import java.io.File

/** O que os testes de aparelho sobre a amostra em [ORIGEM] tem em comum. */
internal object Bancada {
    const val ORIGEM = "/data/local/tmp/ytbench"
    private const val RODADAS = 5

    val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    val resolver get() = ctx.contentResolver

    fun shellBytes(cmd: String): ByteArray {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    /** Os .m4a da amostra. */
    fun amostra() = String(shellBytes("ls $ORIGEM")).lines().map { it.trim() }.filter { it.endsWith(".m4a") }

    fun metadata() = Python.getInstance().getModule("metadata")

    fun lerPython(caminho: String): JSONObject =
        JSONObject(metadata().callAttr("read_file_metadata", caminho).toString())

    fun gravarPython(caminho: String, capa: String) {
        val r = JSONObject(
            metadata().callAttr(
                "rewrite_file_metadata",
                caminho, "Titulo Bench", "Artista Bench", "Album Bench", capa, null, "1999", "7", "1",
            ).toString()
        )
        check(r.optBoolean("success")) { "gravacao falhou: $r" }
    }

    /** Pasta oculta `.ytbench` na arvore Music/YTDown concedida, com `.nomedia` criado primeiro. */
    fun criarPastaOculta(): Uri {
        // A arvore que o usuario concedeu ao app pelo seletor de pastas.
        val arvore = resolver.persistedUriPermissions
            .firstOrNull { it.isWritePermission && it.uri.toString().contains("YTDown") }
            ?.uri
        requireNotNull(arvore) { "o app nao tem a pasta Music/YTDown concedida" }
        val raizDoc = DocumentsContract.buildDocumentUriUsingTree(arvore, DocumentsContract.getTreeDocumentId(arvore))
        val pasta = DocumentsContract.createDocument(resolver, raizDoc, DocumentsContract.Document.MIME_TYPE_DIR, ".ytbench")
        requireNotNull(pasta) { "nao criou .ytbench" }
        // Primeiro o .nomedia: a varredura do app e o MediaStore pulam a pasta.
        DocumentsContract.createDocument(resolver, pasta, "application/octet-stream", ".nomedia")
        return pasta
    }

    /**
     * Uma passada de aquecimento descartada e [RODADAS] rodadas com a ordem das
     * variantes girando a cada rodada, para nenhuma herdar cache da outra.
     * [preparar] fica fora do cronometro. Devolve os ms de cada variante.
     */
    fun <V, A> medirEmRodadas(
        variantes: List<V>,
        nome: (V) -> String,
        alvos: List<A>,
        preparar: (V, A) -> Unit,
        medir: (V, A) -> Unit,
    ): Map<String, List<Double>> {
        for (v in variantes) for (alvo in alvos) {
            preparar(v, alvo)
            medir(v, alvo)
        }
        val tempos = variantes.associate { nome(it) to mutableListOf<Double>() }
        for (rodada in 0 until RODADAS) {
            val ordem = variantes.indices.map { variantes[(it + rodada) % variantes.size] }
            for (v in ordem) for (alvo in alvos) {
                preparar(v, alvo)
                val inicio = System.nanoTime()
                medir(v, alvo)
                tempos.getValue(nome(v)).add((System.nanoTime() - inicio) / 1e6)
            }
        }
        return tempos
    }

    /** Mediana, p95 e media no logcat; todas as medidas num CSV em getExternalFilesDir. */
    fun relatar(tag: String, tempos: Map<String, List<Double>>, csvNome: String) {
        val csv = StringBuilder("variante,ms\n")
        for ((nome, ms) in tempos) {
            ms.forEach { csv.append("$nome,%.3f\n".format(java.util.Locale.ROOT, it)) }
            val o = ms.sorted()
            Log.i(
                tag,
                "%s n=%d mediana=%.1fms p95=%.1fms media=%.1fms".format(
                    nome, o.size, o[o.size / 2], o[(o.size * 95) / 100], o.average(),
                ),
            )
        }
        val saida = File(ctx.getExternalFilesDir(null), csvNome)
        saida.writeText(csv.toString())
        Log.i(tag, "csv=${saida.absolutePath}")
    }
}
