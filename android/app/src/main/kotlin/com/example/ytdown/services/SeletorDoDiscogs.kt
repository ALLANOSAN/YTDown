package com.example.ytdown.services

import com.example.ytdown.utils.MetadataUtils
import org.json.JSONArray

/** Album de origem de uma faixa segundo o Discogs. */
data class AlbumDoDiscogs(
    val album: String,
    val artista: String,
    val ano: String?,
    val tipo: TipoDeLancamento = TipoDeLancamento.ALBUM,
)

/**
 * Escolhe, entre os masters do Discogs que contem a faixa, o album de origem.
 *
 * Mesma ideia do pickOriginalRecording: o mais antigo que seja album. O
 * Discogs marca coletanea, single, EP e video no formato, mas NAO marca ao
 * vivo ("Ao Vivo" do Racionais vem como CD, Album) — esse sai pelo titulo.
 */
object SeletorDoDiscogs {

    /** Video e bootleg nunca entram, nem na escolha manual. */
    private val formatosForaDeTudo = setOf("vhs", "laserdisc", "dvd", "dvd-video", "blu-ray", "unofficial release")
    private val aoVivoNoTitulo = Regex("""\b(live|ao vivo|en vivo|unplugged)\b""", RegexOption.IGNORE_CASE)

    /**
     * "Leviticus (3)": numero que o Discogs usa para separar homonimos.
     * "Petra*": asterisco marca variacao de nome do artista no credito.
     */
    private val desambiguacao = Regex("""\s*(\(\d+\)|\*)$""")

    /** Ordem da lista manual: estudio primeiro, coletanea por ultimo. */
    private val ordem = listOf(
        TipoDeLancamento.ALBUM, TipoDeLancamento.AO_VIVO, TipoDeLancamento.EP,
        TipoDeLancamento.SINGLE, TipoDeLancamento.OUTRO, TipoDeLancamento.COLETANEA,
    )

    fun escolher(masters: JSONArray, artista: String): AlbumDoDiscogs? = todos(masters, artista).firstOrNull()

    /** So os albuns de estudio (origem da faixa), do mais antigo ao mais novo. */
    fun todos(masters: JSONArray, artista: String): List<AlbumDoDiscogs> =
        opcoes(masters, artista).filter { it.tipo == TipoDeLancamento.ALBUM }

    /**
     * Tudo o que tem a faixa, um por nome de disco (a edicao mais antiga),
     * para a escolha manual: ao vivo, EP, single e coletanea incluidos.
     */
    fun opcoes(resultados: JSONArray, artista: String): List<AlbumDoDiscogs> =
        candidatos(resultados, artista)
            .groupBy { MetadataUtils.normalizeForMatch(it.album) }
            .values
            .map { doDisco ->
                // Uma edicao sem "Album" no formato nao rebaixa o disco inteiro.
                val tipo = doDisco.map { it.tipo }.minBy { ordem.indexOf(it) }
                doDisco.minBy { it.ano?.toIntOrNull() ?: 9999 }.copy(tipo = tipo)
            }
            .sortedWith(compareBy<AlbumDoDiscogs> { ordem.indexOf(it.tipo) }.thenBy { it.ano?.toIntOrNull() ?: 9999 })

    private fun tipoDe(album: String, formatos: List<String>) = when {
        "compilation" in formatos -> TipoDeLancamento.COLETANEA
        "single" in formatos -> TipoDeLancamento.SINGLE
        "ep" in formatos -> TipoDeLancamento.EP
        aoVivoNoTitulo.containsMatchIn(album) -> TipoDeLancamento.AO_VIVO
        "album" in formatos -> TipoDeLancamento.ALBUM
        else -> TipoDeLancamento.OUTRO
    }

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
                if (formatos.any { it in formatosForaDeTudo }) return@mapNotNull null
                if (MetadataUtils.chaveDeArtista(nome) != buscado) return@mapNotNull null
                // org.json le `"year": null` como o texto "null".
                val ano = master.optString("year").takeIf { it.isNotBlank() && it != "null" }
                AlbumDoDiscogs(album = album, artista = nome, ano = ano, tipo = tipoDe(album, formatos))
            }
        // chaveDeArtista ignora o "The" (o YouTube escreve "Beatles"), mas "The
        // Scorpions" de 1965 e outra banda: "Now!" foi parar no "Hello
        // Josephine!" dela. Com o nome exato presente, o do "The" sai.
        val exato = MetadataUtils.normalizeForMatch(artista.trim())
        return todos.filter { MetadataUtils.normalizeForMatch(it.artista) == exato }.ifEmpty { todos }
    }
}
