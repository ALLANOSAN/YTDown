package com.example.ytdown.core.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * O embrulho que vai para o evaluateJavascript: o yt-dlp entrega um script que termina em
 * `console.log(JSON.stringify(...))` (feito para deno/node/quickjs) e espera de volta o texto impresso.
 */
class ProtocoloDoMotorJsTest {

    @Test
    fun `saida do console log volta como texto`() {
        val valor = gson("""{"ok":true,"saida":"{\"type\":\"result\"}"}""")
        assertEquals("""{"type":"result"}""", ProtocoloDoMotorJs.ler(valor).getOrThrow())
    }

    @Test
    fun `excecao do script vira falha com a mensagem`() {
        val r = ProtocoloDoMotorJs.ler(gson("""{"ok":false,"erro":"ReferenceError: x is not defined"}"""))
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("ReferenceError"))
    }

    @Test
    fun `valor nulo ou ilegivel vira falha`() {
        // evaluateJavascript devolve "null" quando a expressao nao tem valor (pagina trocada, erro de sintaxe).
        listOf(null, "null", "", "42", "\"nao e json\"").forEach {
            assertTrue("aceitou $it", ProtocoloDoMotorJs.ler(it).isFailure)
        }
    }

    @Test
    fun `embrulho isola o script numa funcao`() {
        val e = ProtocoloDoMotorJs.embrulhar("console.log(1);")
        assertTrue(e.contains("console.log(1);"))
        assertTrue(e.trimEnd().endsWith("})()"))
    }

    /**
     * O embrulho de verdade no V8 do node (o mesmo motor da WebView), avaliado como o
     * evaluateJavascript faz: o valor da expressão, serializado em JSON. Pula sem node.
     */
    @Test
    fun `embrulho roda no v8 e devolve so o console log`() {
        val node = listOf("/usr/bin/node", "/usr/local/bin/node").map(::File).firstOrNull { it.canExecute() }
            ?: System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, "node") }.firstOrNull { it.canExecute() }
        assumeTrue("node ausente", node != null)
        // Igual ao fim do script do ejs: funções e var no topo, require próprio e console.log no fim.
        val script = """
            var lib = { dobro: function (x) { return x * 2; } };
            function require(nome) { return lib[nome]; }
            if (typeof structuredClone !== "function") { function structuredClone(x) { return JSON.parse(JSON.stringify(x)); } }
            console.log(JSON.stringify({ type: "result", valor: require("dobro")(21) }));
        """.trimIndent()
        val arquivo = File.createTempFile("embrulho", ".js").apply { writeText(ProtocoloDoMotorJs.embrulhar(script)); deleteOnExit() }
        val avaliador = "const v=require('vm').runInThisContext(require('fs').readFileSync(process.argv[1],'utf8'));" +
            "process.stdout.write(JSON.stringify(v));"
        val p = ProcessBuilder(node!!.path, "-e", avaliador, arquivo.path).redirectErrorStream(true).start()
        assertTrue(p.waitFor(30, TimeUnit.SECONDS))
        val valor = p.inputStream.bufferedReader().readText()

        assertEquals("""{"type":"result","valor":42}""", ProtocoloDoMotorJs.ler(valor).getOrThrow())
        // Nada vaza para o escopo global: a próxima avaliação começa limpa.
        assertTrue(ProtocoloDoMotorJs.embrulhar("x").contains("(function"))
    }

    private fun gson(json: String) = ProtocoloDoBotGuard.GSON.toJson(json)
}
