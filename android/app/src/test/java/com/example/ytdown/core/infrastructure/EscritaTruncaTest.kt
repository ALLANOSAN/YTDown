package com.example.ytdown.core.infrastructure

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * `openOutputStream(uri)` abre em modo "w", e no Android 10+ "w" NAO trunca:
 * regravar um arquivo menor deixava o fim do antigo colado no novo. Achado
 * no aparelho: 4 de 22 faixas com 18 a 62 KB de sobra depois do fim.
 * Toda escrita por ContentResolver tem que pedir "wt".
 */
class EscritaTruncaTest {

    private val semModo = Regex("""openOutputStream\(\s*[^,()]+\s*\)""")

    @Test
    fun `toda escrita por ContentResolver trunca o arquivo`() {
        val raiz = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.isDirectory }
        val ofensores = raiz.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { arquivo ->
                arquivo.readLines().mapIndexedNotNull { i, linha ->
                    "${arquivo.name}:${i + 1}".takeIf { semModo.containsMatchIn(linha) }
                }
            }
            .toList()

        assertEquals("escritas sem \"wt\": $ofensores", emptyList<String>(), ofensores)
    }
}
