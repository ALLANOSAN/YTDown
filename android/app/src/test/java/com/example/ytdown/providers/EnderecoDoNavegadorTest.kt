package com.example.ytdown.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * O campo do navegador diz "Pesquisar ou digitar URL", mas o texto ia
 * direto para `https://$texto`: "resurrection band full album" virava
 * "https://resurrection band full album" e nada abria.
 */
class EnderecoDoNavegadorTest {

    @Test
    fun `texto com espaco vira pesquisa no YouTube`() {
        assertEquals(
            "https://m.youtube.com/results?search_query=resurrection+band+full+album",
            EnderecoDoNavegador.paraCarregar("  resurrection band full album "),
        )
    }

    @Test
    fun `palavra solta sem ponto tambem e pesquisa`() {
        assertEquals(
            "https://m.youtube.com/results?search_query=Petra",
            EnderecoDoNavegador.paraCarregar("Petra"),
        )
    }

    @Test
    fun `acento e simbolo vao codificados na pesquisa`() {
        assertEquals(
            "https://m.youtube.com/results?search_query=Oficina+G3+%26+Fruto+Sagrado+ao+vivo+%C3%A1lbum",
            EnderecoDoNavegador.paraCarregar("Oficina G3 & Fruto Sagrado ao vivo álbum"),
        )
    }

    @Test
    fun `endereco sem esquema ganha https`() {
        assertEquals("https://youtube.com/watch?v=abc", EnderecoDoNavegador.paraCarregar("youtube.com/watch?v=abc"))
    }

    @Test
    fun `endereco completo fica como esta`() {
        assertEquals("https://m.youtube.com", EnderecoDoNavegador.paraCarregar("https://m.youtube.com"))
        assertEquals("http://exemplo.com/a b", EnderecoDoNavegador.paraCarregar("http://exemplo.com/a b"))
    }

    @Test
    fun `campo vazio nao carrega nada`() {
        assertNull(EnderecoDoNavegador.paraCarregar("   "))
    }

    /**
     * O YouTube troca o endereco sozinho (playlist que avanca, parametros
     * novos) e o campo era reescrito a cada troca, apagando o que o usuario
     * estava digitando.
     */
    @Test
    fun `pagina que muda de endereco nao apaga o que esta sendo digitado`() {
        assertEquals(
            "resurrection ba",
            EnderecoDoNavegador.textoDoCampo(urlDaPagina = "https://m.youtube.com/watch?v=x", digitando = "resurrection ba"),
        )
    }

    @Test
    fun `sem nada sendo digitado o campo mostra a pagina`() {
        assertEquals(
            "https://m.youtube.com/watch?v=x",
            EnderecoDoNavegador.textoDoCampo(urlDaPagina = "https://m.youtube.com/watch?v=x", digitando = null),
        )
    }
}
