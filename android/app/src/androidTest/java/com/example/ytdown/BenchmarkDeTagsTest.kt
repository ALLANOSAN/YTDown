package com.example.ytdown

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * Mede no aparelho quanto custa ler e gravar tags pelo caminho atual
 * (copia SAF -> cache -> Mutagen -> copia de volta) e por alternativas.
 *
 * Nao roda com o resto dos testes: precisa dos arquivos reais em
 * /data/local/tmp/ytbench (amostra da biblioteca, copiada antes) e e
 * disparado a mao com `am instrument ... -e class ...BenchmarkDeTagsTest`.
 * Nunca usar connectedAndroidTest para ele: o Gradle desinstala o app no
 * fim e apaga o banco e as permissoes de pasta do usuario.
 *
 * Metodo:
 * - cada variante roda os mesmos arquivos, em RODADAS rodadas, com a ordem
 *   das variantes girando a cada rodada para nenhuma herdar cache da outra
 * - a primeira chamada ao Python (import do Mutagen) e medida a parte: so
 *   acontece uma vez por processo e distorceria a mediana
 * - gravacao parte sempre de uma copia restaurada do original; restaurar
 *   fica fora do cronometro
 * - o "SAF" e simulado com arquivos do proprio app: o custo de IPC do SAF
 *   fica de fora, o que favorece o caminho atual (estimativa conservadora)
 */
class BenchmarkDeTagsTest {

    companion object {
        private const val TAG = "BenchTags"
        private const val RODADAS = 5
        private const val ORIGEM = "/data/local/tmp/ytbench"

        private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
        private lateinit var originais: File
        private lateinit var biblioteca: File
        private lateinit var cache: File
        private lateinit var capas: File

        @JvmStatic
        @BeforeClass
        fun preparar() {
            val raiz = File(ctx.filesDir, "bench").apply { deleteRecursively(); mkdirs() }
            originais = File(raiz, "originais").apply { mkdirs() }
            biblioteca = File(raiz, "biblioteca").apply { mkdirs() }
            cache = File(raiz, "cache").apply { mkdirs() }
            capas = File(raiz, "capas").apply { mkdirs() }

            // O app nao le /data/local/tmp (SELinux); o shell le e entrega o conteudo.
            val lista = shell("ls $ORIGEM").lines().map { it.trim() }.filter { it.endsWith(".m4a") }
            assertTrue("sem arquivos em $ORIGEM", lista.isNotEmpty())
            for (nome in lista) {
                File(originais, nome).writeBytes(shellBytes("cat $ORIGEM/$nome"))
            }

            PythonBridge.initializePython(ctx)
        }

        private fun shellBytes(cmd: String): ByteArray {
            val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
            return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
        }

        private fun shell(cmd: String) = String(shellBytes(cmd))

        private fun metadata() = Python.getInstance().getModule("metadata")
    }

    private fun arquivos() = originais.listFiles()!!.sortedBy { it.name }

    /** Restaura a "biblioteca" a partir dos originais. Fora do cronometro. */
    private fun restaurar(nome: String): File =
        File(originais, nome).copyTo(File(biblioteca, nome), overwrite = true)

    /** Mesmas duas copias de ida que o MediaImportProcessor.processarViaSaf faz. */
    private fun copiarComoOApp(origem: File): File {
        val crua = File(cache, "crua_${origem.name}.bin")
        origem.inputStream().use { input -> crua.outputStream().use { input.copyTo(it) } }
        val temp = File(cache, "temp_${origem.name}")
        crua.copyTo(temp, overwrite = true)
        crua.delete()
        return temp
    }

    /** Copia de volta, como o openOutputStream(uri, "wt") do app. */
    private fun devolverComoOApp(temp: File, destino: File) {
        destino.outputStream().use { output -> temp.inputStream().use { it.copyTo(output) } }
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

    private interface Variante {
        val nome: String
        fun antes(arquivo: File) {}
        fun medir(arquivo: File)
    }

    private val variantes: List<Variante> by lazy {
        listOf(
            object : Variante {
                override val nome = "leitura_atual"
                override fun medir(arquivo: File) {
                    val temp = copiarComoOApp(arquivo)
                    lerPython(temp.absolutePath)
                    temp.delete()
                }
            },
            object : Variante {
                override val nome = "leitura_python_direta"
                override fun medir(arquivo: File) {
                    lerPython(arquivo.absolutePath)
                }
            },
            object : Variante {
                override val nome = "gravacao_atual"
                override fun antes(arquivo: File) { restaurar(arquivo.name) }
                override fun medir(arquivo: File) {
                    val temp = copiarComoOApp(arquivo)
                    gravarPython(temp.absolutePath, capaDe(arquivo.name))
                    devolverComoOApp(temp, arquivo)
                    temp.delete()
                }
            },
            object : Variante {
                override val nome = "gravacao_python_direta"
                override fun antes(arquivo: File) { restaurar(arquivo.name) }
                override fun medir(arquivo: File) {
                    gravarPython(arquivo.absolutePath, capaDe(arquivo.name))
                }
            },
        )
    }

    /** Capa real de cada faixa, extraida uma vez antes de medir. */
    private fun capaDe(nome: String): String = File(capas, "$nome.jpg").absolutePath

    @Test
    fun medir() {
        val lista = arquivos()
        lista.forEach { restaurar(it.name) }

        // Partida do Python: o primeiro read importa o Mutagen. So uma vez por processo.
        val t0 = System.nanoTime()
        lerPython(File(biblioteca, lista.first().name).absolutePath)
        val partidaMs = (System.nanoTime() - t0) / 1e6
        Log.i(TAG, "partida_python_ms=%.1f".format(partidaMs))

        for (f in lista) {
            val r = JSONObject(
                metadata().callAttr(
                    "extract_embedded_artwork", File(biblioteca, f.name).absolutePath, capaDe(f.name),
                ).toString()
            )
            check(r.optBoolean("success")) { "sem capa em ${f.name}: $r" }
        }

        // Aquecimento: uma passada completa de cada variante, descartada.
        for (v in variantes) for (f in lista) {
            val alvo = File(biblioteca, f.name)
            v.antes(alvo)
            v.medir(alvo)
        }

        val tempos = variantes.associate { it.nome to mutableListOf<Double>() }
        for (rodada in 0 until RODADAS) {
            val ordem = variantes.indices.map { variantes[(it + rodada) % variantes.size] }
            for (v in ordem) for (f in lista) {
                val alvo = File(biblioteca, f.name)
                v.antes(alvo)
                val inicio = System.nanoTime()
                v.medir(alvo)
                tempos.getValue(v.nome).add((System.nanoTime() - inicio) / 1e6)
            }
        }

        val csv = StringBuilder("variante,ms\n")
        for ((nome, ms) in tempos) {
            ms.forEach { csv.append("$nome,%.3f\n".format(java.util.Locale.ROOT, it)) }
            val ordenado = ms.sorted()
            Log.i(
                TAG,
                "%s n=%d mediana=%.1fms p95=%.1fms media=%.1fms".format(
                    nome, ordenado.size, ordenado[ordenado.size / 2],
                    ordenado[(ordenado.size * 95) / 100], ordenado.average(),
                ),
            )
        }
        File(ctx.getExternalFilesDir(null), "bench_tags.csv").writeText(csv.toString())
        Log.i(TAG, "csv=" + File(ctx.getExternalFilesDir(null), "bench_tags.csv").absolutePath)
    }
}
