package com.example.ytdown.core.business

/**
 * Nome exibido e navegável dos grupos da Biblioteca (abas Artistas/Álbuns). O banco carrega o literal
 * "null" (`optString` sobre `JSONObject.NULL`): sem isto o grupo aparece "null" e o clique quebra o
 * NavController ("Wrong argument type for 'playlistId'"). A lista (groupBy) e o detalhe (filter) usam
 * a mesma chave.
 */
object AgrupamentoDaBiblioteca {

    const val DESCONHECIDO = "Desconhecido"

    /** Nulo, vazio ou "null" viram "Desconhecido"; nome legítimo passa intacto (inclusive com "/"). */
    fun chave(valor: String?): String =
        if (valor.isNullOrBlank() || valor.equals("null", ignoreCase = true)) DESCONHECIDO else valor

    /** Chave com chave (não valor cru com título): é o que põe a faixa "null" dentro de "Desconhecido". */
    fun pertenceAoGrupo(valor: String?, tituloDoGrupo: String): Boolean = chave(valor) == tituloDoGrupo
}
