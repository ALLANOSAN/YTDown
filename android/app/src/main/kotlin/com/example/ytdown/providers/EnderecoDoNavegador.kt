package com.example.ytdown.providers

import java.net.URLEncoder

/** Regras do campo de endereco do navegador, sem Android para poder testar. */
object EnderecoDoNavegador {

    private const val PESQUISA_YOUTUBE = "https://m.youtube.com/results?search_query="
    private val esquema = Regex("^https?://", RegexOption.IGNORE_CASE)

    /**
     * O que carregar para o texto digitado, ou null se nao ha nada.
     *
     * O campo diz "Pesquisar ou digitar URL", mas tudo ia para `https://$texto`:
     * "resurrection band full album" virava um endereco invalido. Texto com
     * espaco ou sem ponto e pesquisa no YouTube; o resto e endereco.
     */
    fun paraCarregar(texto: String): String? {
        val t = texto.trim()
        if (t.isEmpty()) return null
        if (esquema.containsMatchIn(t)) return t
        if (t.any { it.isWhitespace() } || '.' !in t) {
            return PESQUISA_YOUTUBE + URLEncoder.encode(t, "UTF-8")
        }
        return "https://$t"
    }

    /**
     * O YouTube troca o endereco sozinho (playlist que avanca, parametros
     * novos). Enquanto o usuario digita, o campo e dele; a pagina so aparece
     * quando ele nao esta editando.
     */
    fun textoDoCampo(urlDaPagina: String, digitando: String?): String = digitando ?: urlDaPagina
}
