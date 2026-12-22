package com.example.ytdown.utils

import java.util.regex.Pattern

/**
 * Utilitários para processamento de metadados de mídia.
 * Migrado do Flutter (lib/utils/metadata_utils.dart) para garantir paridade de lógica.
 */
object MetadataUtils {
    
    private val artistSeparators = listOf(" - ", " – ", " — ", " | ")
    
    private val generatedSuffixPattern = Pattern.compile("[_-][0-9a-f]{6,}$", Pattern.CASE_INSENSITIVE)
    private val uuidSuffixPattern = Pattern.compile("[_-][0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", Pattern.CASE_INSENSITIVE)
    
    private val baseUnknownValues = setOf(
        "unknown", "unknown artist", "desconhecido", "artista desconhecido",
        "videoplayback", "ytdown", "n/a", "sem título",
        // org.json no Android le `artist: null` do Python como o texto "null"
        "null"
    )

    fun normalizeMetadataText(value: String, stripGeneratedSuffix: Boolean = true): String {
        var normalized = value.trim()

        if (stripGeneratedSuffix) {
            // Antes de trocar "_" por espaço — senão o sufixo gerado com
            // underscore ("Song_a1b2c3d4"), que é o caso comum, deixa de casar.
            // UUID antes do hex genérico: o genérico comeria o último grupo do
            // UUID e o padrão de UUID nunca mais casaria.
            normalized = uuidSuffixPattern.matcher(normalized).replaceAll("")
            normalized = generatedSuffixPattern.matcher(normalized).replaceAll("")
        }

        // Substitui múltiplos underscores por espaços
        normalized = normalized.replace(Regex("[_]+"), " ")

        // Limpa espaços duplos
        return normalized.replace(Regex("\\s+"), " ").trim()
    }

    // Grupo entre parênteses/colchetes, ex: "(m4a 128k)" ou "[320kbps]"
    private val bracketGroupPattern = Regex("""[(\[]([^)\]]*)[)\]]""")

    // Token aceitável dentro de um grupo de lixo: formato, bitrate ou unidade
    private val junkTokenPattern =
        Regex("""^(?:mp3|m4a|aac|ogg|opus|wav|flac|webm|mp4|\d{2,4}(?:k|kb|kbps|kbit)?|k|kb|kbps|kbit|bps)$""", RegexOption.IGNORE_CASE)

    // Pelo menos um token precisa ser "forte" (formato ou bitrate com unidade),
    // senão "(2011)" seria confundido com lixo e o ano do título sumiria.
    private val strongJunkTokenPattern =
        Regex("""^(?:mp3|m4a|aac|ogg|opus|wav|flac|webm|mp4|\d{2,4}(?:k|kb|kbps|kbit)|k|kb|kbps|kbit|bps)$""", RegexOption.IGNORE_CASE)

    // "01. ", "3 - ", "02) " — numeração com pontuação é sempre faixa
    private val punctuatedTrackPattern = Regex("""^\d{1,3}\s*[.\-_)]+\s*""")

    // "02 " — número com zero à esquerda é faixa; "50 Ways" e "99 Problems" não são
    private val paddedTrackPattern = Regex("""^0\d{0,2}\s+""")

    /**
     * "Track 07 My Love" — rotulo que o proprio download deixa quando a fonte
     * nao traz titulo. Nao e sentinela nem numero solto, entao passava intacto
     * para a query do MusicBrainz e zerava o resultado: sem album, sem ano e
     * com a capa errada. O `\b` impede casar "Tracks of My Tears".
     */
    private val trackLabelPattern = Regex("""^track\b\s*\d{1,3}\s*[.\-_)]*\s*""", RegexOption.IGNORE_CASE)

    /**
     * Limpa um título derivado de NOME DE ARQUIVO.
     *
     * Remove numeração de faixa e sufixos de formato/bitrate que rippers e sites
     * de conversão deixam no nome, ex:
     *   "02 Get Back To The Bible(m4a 128k)" -> "Get Back To The Bible"
     *
     * Não usar em títulos que já vêm de metadados confiáveis (yt-dlp, MusicBrainz):
     * "02 Ghosts I" e "Song (2011)" são títulos legítimos.
     */
    // Marcacao que o YouTube poe no titulo e que nao e nome de musica.
    // "live" fica de fora: "(Live)" e outra gravacao, nao ruido.
    private val versionNoisePattern = Regex(
        """\b(?:album version|single version|official|oficial|v[ií]deo|videoclipe|clipe|lyrics?|letra|legendad[oa]|[aá]udio|remaster(?:ed)?|visualizer|hd|hq|4k|explicit)\b""",
        RegexOption.IGNORE_CASE
    )
    private val trailingSegmentPattern = Regex("""\s+-\s+([^-]+)$""")

    /**
     * Titulo para consultar o MusicBrainz: sem a marcacao de versao/video do
     * YouTube. "Jekyll & Hyde (Jekyll & Hyde Album Version)" nao casava a frase
     * Lucene e o picker nunca via titulo exato. Separado de [cleanFilenameTitle]
     * de proposito: aquele decide quem o Reparar Tags considera sujo, e mudar
     * o criterio reprocessaria a biblioteca inteira.
     */
    fun tituloParaBusca(value: String): String {
        var titulo = bracketGroupPattern.replace(restaurarContracoes(composto(apostrofoAscii(value)))) { m ->
            if (versionNoisePattern.containsMatchIn(m.groupValues[1])) "" else m.value
        }.replace(Regex("\\s+"), " ").trim()
        while (true) {
            val m = trailingSegmentPattern.find(titulo) ?: break
            if (!versionNoisePattern.containsMatchIn(m.groupValues[1])) break
            titulo = titulo.substring(0, m.range.first).trim()
        }
        return titulo.ifBlank { value.trim() }
    }

    fun cleanFilenameTitle(value: String): String {
        val normalized = normalizeMetadataText(value)

        val withoutJunk = bracketGroupPattern.replace(normalized) { match ->
            val tokens = match.groupValues[1].split(Regex("""[\s,._-]+""")).filter { it.isNotBlank() }
            val isJunk = tokens.isNotEmpty() &&
                tokens.all { junkTokenPattern.matches(it) } &&
                tokens.any { strongJunkTokenPattern.matches(it) }
            val ehMarcacaoDeVideo = tokens.isNotEmpty() && tokens.all { it.lowercase() in palavrasDeVideo }
            if (isJunk || ehMarcacaoDeVideo) "" else match.value
        }

        val withoutTrack = withoutJunk
            .replaceFirst(trackLabelPattern, "")
            .replaceFirst(punctuatedTrackPattern, "")
            .replaceFirst(paddedTrackPattern, "")

        val cleaned = withoutTrack.replace(Regex("\\s+"), " ").trim()
        return cleaned.ifBlank { normalized }
    }

    /**
     * Marcacao do video, nao da musica: "(HQ)", "[HD]", "(Official Music
     * Video)", "(Lyric Video)". So o grupo inteiro feito dessas palavras —
     * "(Live)", "(Remastered 2011)" e "(Album Version)" dizem qual gravacao e,
     * e ficam. Visto no aparelho: 10 faixas salvas como "... (HQ)".
     */
    private val palavrasDeVideo = setOf(
        "official", "oficial", "music", "video", "vídeo", "videoclipe", "clipe", "lyric", "lyrics",
        "letra", "legendado", "legendada", "audio", "áudio", "visualizer", "hd", "hq", "4k", "1080p", "720p",
    )

    /**
     * Tenta adivinhar o artista a partir do título do vídeo.
     * Ex: "Linkin Park - Numb" -> "Linkin Park"
     */
    fun guessArtistFromTitle(title: String): String? {
        val normalizedTitle = normalizeMetadataText(title)
        
        for (separator in artistSeparators) {
            if (normalizedTitle.contains(separator)) {
                val candidate = normalizedTitle.split(separator).first().trim()
                if (!isUnknownMetadata(candidate) && candidate.length >= 2) {
                    return toTitleCase(candidate)
                }
            }
        }
        return null
    }

    fun guessAlbumFromTitle(title: String): String? {
        val normalizedTitle = normalizeMetadataText(title)

        for (separator in artistSeparators) {
            if (normalizedTitle.contains(separator)) {
                val parts = normalizedTitle.split(separator, limit = 2)
                if (parts.size == 2) {
                    val candidate = parts[1].trim()
                    if (!isUnknownMetadata(candidate) && candidate.length >= 2) {
                        return toTitleCase(candidate)
                    }
                }
            }
        }
        return null
    }

    /**
     * O item da biblioteca ainda precisa passar pelo enriquecimento?
     *
     * Não basta o campo estar PREENCHIDO. "02 Get Back To The Bible(m4a 128k)"
     * não é sentinela, então o critério antigo (só `isUnknownMetadata`) o dava
     * como pronto e o botão "Reparar Tags" pulava para sempre justamente o caso
     * que ele existe para consertar.
     *
     * O teste do título é ele mesmo contra [cleanFilenameTitle]: se a limpeza
     * muda alguma coisa, o que está gravado ainda é nome de arquivo, não título.
     * Como `cleanFilenameTitle` preserva "50 Ways...", "Song (Live)" e afins,
     * título legítimo não é marcado como sujo — o que importa, senão todo scan
     * reprocessaria a biblioteca inteira e martelaria o MusicBrainz.
     */
    fun needsMetadataRepair(
        title: String?,
        artist: String?,
        album: String?,
        hasArtwork: Boolean
    ): Boolean {
        if (!hasArtwork) return true
        if (isUnknownMetadata(title) || isUnknownMetadata(artist) || isUnknownMetadata(album)) {
            return true
        }
        val atual = title.orEmpty().trim()
        return cleanFilenameTitle(atual) != atual
    }

    /**
     * Marca de versao ao vivo no titulo: "(MTV Unplugged)", "[Live]",
     * "- Ao Vivo". So dentro de parenteses/colchetes ou depois de " - ":
     * "Live and Let Die" e titulo, nao marca.
     */
    private val palavraAoVivo = Regex("""\b(mtv unplugged|unplugged|live|ao vivo|en vivo|acústico|acustico)\b""", RegexOption.IGNORE_CASE)
    private val grupoAoVivo = Regex("""\s*[(\[]([^)\]]*)[)\]]""")
    private val segmentoAoVivo = Regex("""\s+-\s+([^-]+)$""")

    /** O texto da marca ao vivo ("MTV Unplugged"), ou null se o titulo nao tem. */
    fun marcaDeAoVivo(title: String?): String? {
        if (title.isNullOrBlank()) return null
        grupoAoVivo.findAll(title).forEach { m ->
            if (palavraAoVivo.containsMatchIn(m.groupValues[1])) return m.groupValues[1].trim()
        }
        segmentoAoVivo.find(title)?.let { m ->
            if (palavraAoVivo.containsMatchIn(m.groupValues[1])) return m.groupValues[1].trim()
        }
        return null
    }

    /** O titulo sem a marca ao vivo: "Blackout (MTV Unplugged)" -> "Blackout". */
    fun semMarcaDeAoVivo(title: String): String {
        var t = grupoAoVivo.replace(title) { m ->
            if (palavraAoVivo.containsMatchIn(m.groupValues[1])) "" else m.value
        }.trim()
        segmentoAoVivo.find(t)?.let { m ->
            if (palavraAoVivo.containsMatchIn(m.groupValues[1])) t = t.substring(0, m.range.first).trim()
        }
        return t.ifBlank { title.trim() }
    }

    /**
     * Forma canonica para comparar titulo/artista entre fontes diferentes.
     *
     * O MusicBrainz mistura o apostrofo tipografico U+2019 ("Angel’s Disguise")
     * com o ASCII ("It's Already Done") no catalogo da mesma banda, e alterna a
     * caixa ("Enough Is Enough" / "Enough is Enough"). O titulo vindo do YouTube
     * traz sempre ASCII, entao comparar as strings cruas rejeitava match correto.
     */
    fun normalizeForMatch(value: String): String =
        composto(apostrofoAscii(value)).replace(hifens, "-").lowercase()

    /**
     * Hifen tipografico (U+2010..U+2015, U+2212) vira "-". O MusicBrainz grava
     * "Hell‐Cat" (Scorpions) com U+2010 e o YouTube "Hell-Cat": a chave do
     * titulo nao casava e a faixa caia como nao encontrada.
     */
    private val hifens = Regex("[‐-―−]")

    /**
     * Acento decomposto ("a" + U+0301) vira o caractere unico. "Diario de um
     * Detento" estava gravado assim: igual na tela, diferente para a busca.
     */
    fun composto(value: String): String = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFC)

    /**
     * Nome de arquivo trocou o apostrofo por espaco ("Let s Rock", "Don t
     * Believe Her"). So as contracoes conhecidas: "Plan B" e "Vitamin D" ficam.
     */
    fun restaurarContracoes(value: String): String {
        // "Life s Like a River", "Duca s Jam": " s " solto e sempre possessivo.
        val comPossessivo = possessivoComEspaco.replace(value) { m -> "${m.groupValues[1]}'s" }
        return contracaoComEspaco.replace(comPossessivo) { m -> "${m.groupValues[1]}'${m.groupValues[2]}" }
    }

    private val possessivoComEspaco = Regex("""\b(\w+) s\b""")

    private val contracaoComEspaco = Regex(
        """\b(don|can|won|didn|doesn|isn|aren|wasn|weren|couldn|shouldn|wouldn|ain|let|it|that|he|she|what|there|here|who|i|you|we|they) (t|s|m|re|ll|ve)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Forma de comparar titulos de gravacao: alem de [normalizeForMatch],
     * hifen vale espaco. O estudio do Racionais e "Expresso da meia-noite" e
     * so o ao vivo e "meia noite" — sem isso o ao vivo virava o album.
     */
    fun chaveDeTitulo(value: String): String =
        // "Benny & Sue" no MusicBrainz, "Benny And Sue" no YouTube.
        normalizeForMatch(value).replace("&", " and ").replace('-', ' ').replace(Regex("\\s+"), " ").trim()

    /**
     * Acento agudo, crase e aspas tipograficas usados como apostrofo viram
     * ASCII: "He\u00B4s My Life" nao casava "He's My Life" no MusicBrainz.
     */
    fun apostrofoAscii(value: String): String = value.replace(apostrofos, "'")

    private val apostrofos = Regex("[\u00B4\u0060\u2018\u2019]")

    /**
     * Remove o prefixo "Artista - " do titulo, ignorando caixa.
     *
     * `removePrefix` do Kotlin nao aceita ignoreCase e devolve a string intacta
     * quando nao casa exato — combinado com um `startsWith(ignoreCase = true)`
     * o titulo do YouTube em caixa alta ("WHITECROSS - ...") seguia inteiro
     * para a query do MusicBrainz e zerava o resultado.
     */
    /**
     * Tira do comeco do titulo os pedacos "X - " em que X e o proprio artista
     * ou album da faixa. Nome de arquivo antigo virou titulo em 48 faixas
     * ("Leviticus - I'm A Believer", "Album - Leviticus - Faixa") e, buscado
     * assim, o MusicBrainz nao acha nada. Pedaco que nao bate fica: "Love -
     * Pt. 2" e nome de musica.
     */
    fun tituloSemPrefixos(
        title: String,
        artist: String?,
        album: String?,
        outrosNomes: Collection<String> = emptyList(),
    ): String {
        // "\"Coming Home\" - Album \"High Gear\" - Artist \"Whitecross\"": video rotulado.
        tituloRotulado.matchEntire(title.trim())?.let { return it.groupValues[1].trim() }

        val doArtista = artist?.let { chaveDePrefixo(it) }.orEmpty()
        // outrosNomes: variacoes do artista ("Rez Band" e a Resurrection Band).
        // Generica ("Band", "The Band") nao conta: "Band - Of Gold" e musica.
        val conhecidos = listOfNotNull(artist, album).map { chaveDePrefixo(it) }.filter { it.isNotEmpty() } +
            outrosNomes.map { chaveDePrefixo(it) }.filter { it.length >= 3 && it !in nomesGenericos }
        // "Racionais - ..." com o artista "Racionais Mc": o nome curto tambem e a
        // banda. So nessa direcao — "Queen of Hearts" nao e o Queen.
        fun ehConhecido(parte: String): Boolean {
            val chave = chaveDePrefixo(parte)
            return chave in conhecidos || (chave.length >= 3 && doArtista.startsWith("$chave "))
        }
        // "Whitecross- Frank": o hifen colado tambem separa; "Spider-Man" nao.
        val partes = title.split(separadorDeTitulo).toMutableList()
        while (partes.size > 1 && ehConhecido(partes.first())) {
            partes.removeAt(0)
        }
        // "Crime vai e vem - Racionais Mcs": a banda tambem vem no fim.
        while (partes.size > 1 && ehConhecido(partes.last())) {
            partes.removeAt(partes.lastIndex)
        }
        return partes.joinToString(" - ").trim()
    }

    private val nomesGenericos = setOf("band", "banda", "group", "grupo")

    private val separadorDeTitulo = Regex("""\s*-\s+""")
    private val tituloRotulado = Regex(
        """^"?(.+?)"?\s+-\s+Album\s+"?.+?"?\s+-\s+Artist\s+"?.+?"?$""",
        RegexOption.IGNORE_CASE,
    )

    private fun chaveDePrefixo(valor: String): String = chaveDeArtista(valor)

    /**
     * Forma de comparar nomes de artista entre YouTube, tag antiga e
     * MusicBrainz: sem "The", sem apostrofo/ponto e sem o "s" final de cada
     * palavra. "Racionais Mc", "Racionais Mcs" e "Racionais MC\u2019s" sao a
     * mesma banda; exigir o nome exato rejeitava 19 faixas.
     */
    fun chaveDeArtista(nome: String): String =
        normalizeForMatch(nome.trim()).removePrefix("the ")
            .replace(Regex("['.]"), "")
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .joinToString(" ") { it.removeSuffix("s") }

    fun stripArtistPrefix(title: String, artist: String): String {
        if (artist.isBlank()) return title
        val prefix = "${artist.trim()} - "
        if (!title.startsWith(prefix, ignoreCase = true)) return title
        return title.substring(prefix.length).trim()
    }

    /**
     * Converte sentinelas de "sem artista" em string vazia.
     *
     * O parser de filename devolve "Unknown" quando não acha separador. Tratado
     * como artista real, isso vira `artist:"Unknown"` na query do MusicBrainz
     * (zero resultados) e ainda faz o guard de fallback rejeitar o match certo —
     * o arquivo termina sem álbum, sem ano, sem faixa e sem capa.
     */
    fun sanitizeArtist(value: String?): String {
        val trimmed = (value ?: "").trim()
        if (isUnknownMetadata(trimmed)) return ""
        // Nome de canal do YouTube ("Banda - Topic", "BandaVEVO") nao e
        // artista: nao casa no MusicBrainz e o sufixo ia parar na tag.
        return trimmed.replace(youtubeChannelSuffix, "").trim().ifEmpty { trimmed }
    }

    private val youtubeChannelSuffix = Regex("""(?:\s+-\s+Topic|\s*VEVO)$""", RegexOption.IGNORE_CASE)

    fun isUnknownMetadata(value: String?): Boolean {
        val normalized = (value ?: "").trim().lowercase()
        return normalized.isEmpty() || baseUnknownValues.contains(normalized)
    }

    /**
     * Converte texto para Title Case (Ex: "numb" -> "Numb")
     */
    fun toTitleCase(input: String): String {
        if (input.isBlank()) return input
        return input.split(" ").joinToString(" ") { word ->
            val firstChar = word.firstOrNull()
            // Só capitaliza palavra que veio inteira em minúsculas. O guard
            // antigo checava a primeira letra de word.lowercase(), que é sempre
            // minúscula — então todo nome passava pelo lowercase() e "AC/DC"
            // virava "Ac/dc", "MGMT" virava "Mgmt", "iPhone" virava "Iphone".
            if (firstChar != null && firstChar.isLowerCase() && word.none { it.isUpperCase() }) {
                word.replaceFirstChar { it.titlecase() }
            } else {
                word
            }
        }
    }
}
