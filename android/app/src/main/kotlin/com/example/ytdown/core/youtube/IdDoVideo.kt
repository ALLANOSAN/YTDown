package com.example.ytdown.core.youtube

/** Tira o id de 11 caracteres de um link do YouTube: o token de player é amarrado a ele. */
object IdDoVideo {
    private val ID = "([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])"
    private val padroes = listOf(
        Regex("""^(?:https?://)?(?:[a-z0-9-]+\.)?youtube\.com/watch\?(?:.*&)?v=$ID""", RegexOption.IGNORE_CASE),
        Regex("""^(?:https?://)?(?:[a-z0-9-]+\.)?youtube\.com/(?:shorts|embed|live|v)/$ID""", RegexOption.IGNORE_CASE),
        Regex("""^(?:https?://)?youtu\.be/$ID""", RegexOption.IGNORE_CASE),
    )

    fun de(url: String): String? {
        val limpa = url.trim()
        return padroes.firstNotNullOfOrNull { it.find(limpa)?.groupValues?.get(1) }
    }
}
