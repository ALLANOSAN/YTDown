package com.example.ytdown.services

import com.example.ytdown.utils.MetadataUtils
import org.json.JSONArray

/** Album de origem de uma faixa segundo o Discogs. */
data class AlbumDoDiscogs(val album: String, val artista: String, val ano: String?)

/**
 * Escolhe, entre os masters do Discogs que contem a faixa, o album de origem.
 *
 * Mesma ideia do pickOriginalRecording: o mais antigo que seja album. O
 * Discogs marca coletanea, single, EP e video no formato, mas NAO marca ao
 * vivo ("Ao Vivo" do Racionais vem como CD, Album) — esse sai pelo titulo.
 */
object SeletorDoDiscogs {

    private val formatosRejeitados = setOf(
        "compilation", "single", "ep", "vhs", "laserdisc", "dvd", "dvd-video", "blu-ray", "unofficial release",
    )
    private val aoVivoNoTitulo = Regex("""\b(live|ao vivo|en vivo|unplugged)\b""", RegexOption.IGNORE_CASE)

    /**
     * "Leviticus (3)": numero que o Discogs usa para separar homonimos.
     * "Petra*": asterisco marca variacao de nome do artista no credito.
     */
    private val desambiguacao = Regex("""\s*(\(\d+\)|\*)$""")

    fun escolher(masters: JSONArray, artista: String): AlbumDoDiscogs? = todos(masters, artista).firstOrNull()

    /**
     * Todos os albuns de origem possiveis, um por nome de album (a edicao mais
     * antiga de cada), do mais antigo para o mais novo. Usado pela correcao
     * manual de faixa, onde quem escolhe e o usuario.
     */
    fun todos(masters: JSONArray, artista: String): List<AlbumDoDiscogs> =
        candidatos(masters, artista)
            .groupBy { MetadataUtils.normalizeForMatch(it.album) }
            .values
            .map { doAlbum -> doAlbum.minBy { it.ano?.toIntOrNull() ?: 9999 } }
            .sortedBy { it.ano?.toIntOrNull() ?: 9999 }

    private fun candidatos(masters: JSONArray, artista: String): List<AlbumDoDiscogs> {
        val buscado = MetadataUtils.chaveDeArtista(artista)
        val todos = (0 until masters.length())
            .mapNotNull { masters.optJSONObject(it) }
            .mapNotNull { master ->
                // O titulo do master e "Artista - Album".
                val partes = master.optString("title").split(" - ", limit = 2)
                if (partes.size < 2) return@mapNotNull null
                val nome = partes[0].replace(desambiguacao, "").trim()
                val album = partes[1].trim()
                val formatos = master.optJSONArray("format")
                    ?.let { f -> (0 until f.length()).map { f.optString(it).lowercase() } }
                    .orEmpty()
                val ehAlbum = "album" in formatos && formatos.none { it in formatosRejeitados }
                if (!ehAlbum || aoVivoNoTitulo.containsMatchIn(album)) return@mapNotNull null
                if (MetadataUtils.chaveDeArtista(nome) != buscado) return@mapNotNull null
                // org.json le `"year": null` como o texto "null".
                val ano = master.optString("year").takeIf { it.isNotBlank() && it != "null" }
                AlbumDoDiscogs(album = album, artista = nome, ano = ano)
            }
        // chaveDeArtista ignora o "The" (o YouTube escreve "Beatles"), mas "The
        // Scorpions" de 1965 e outra banda: "Now!" foi parar no "Hello
        // Josephine!" dela. Com o nome exato presente, o do "The" sai.
        val exato = MetadataUtils.normalizeForMatch(artista.trim())
        val exatos = todos.filter { MetadataUtils.normalizeForMatch(it.artista) == exato }
        return exatos.ifEmpty { todos }
    }
}
