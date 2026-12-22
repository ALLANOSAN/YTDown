package com.example.ytdown.utils

import java.util.regex.Pattern

/** Utilitários para processamento de metadados de mídia. */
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

    private val espacos = Regex("\\s+")

    fun normalizeMetadataText(value: String, stripGeneratedSuffix: Boolean = true): String {
        var normalized = value.trim()
        if (stripGeneratedSuffix) {
            // Antes de trocar "_" por espaço, senão "Song_a1b2c3d4" (o caso comum) deixa de casar.
            // UUID antes do hex genérico: o genérico comeria o último grupo do UUID.
            normalized = uuidSuffixPattern.matcher(normalized).replaceAll("")
            normalized = generatedSuffixPattern.matcher(normalized).replaceAll("")
        }
        return normalized.replace(Regex("[_]+"), " ").replace(espacos, " ").trim()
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

    // "Track 07 My Love": rotulo que o download deixa sem titulo na fonte; passava para
    // a query do MusicBrainz e zerava o resultado. O `\b` impede casar "Tracks of My Tears".
    private val trackLabelPattern = Regex("""^track\b\s*\d{1,3}\s*[.\-_)]*\s*""", RegexOption.IGNORE_CASE)

    // Marcacao que o YouTube poe no titulo e que nao e nome de musica.
    // "live" fica de fora: "(Live)" e outra gravacao, nao ruido.
    private val versionNoisePattern = Regex(
        """\b(?:album version|single version|official|oficial|v[ií]deo|videoclipe|clipe|lyrics?|letra|legendad[oa]|[aá]udio|remaster(?:ed)?|visualizer|hd|hq|4k|explicit)\b""",
        RegexOption.IGNORE_CASE
    )
    private val trailingSegmentPattern = Regex("""\s+-\s+([^-]+)$""")

    /**
     * Titulo para consultar o MusicBrainz, sem a marcacao de versao/video do YouTube.
     * Separado de [cleanFilenameTitle] de proposito: aquele decide quem o Reparar Tags
     * considera sujo, e mudar o criterio reprocessaria a biblioteca inteira.
     */
    fun tituloParaBusca(value: String): String {
        var titulo = bracketGroupPattern.replace(restaurarContracoes(composto(apostrofoAscii(value)))) { m ->
            if (versionNoisePattern.containsMatchIn(m.groupValues[1])) "" else m.value
        }.replace(espacos, " ").trim()
        while (true) {
            val m = trailingSegmentPattern.find(titulo) ?: break
            if (!versionNoisePattern.containsMatchIn(m.groupValues[1])) break
            titulo = titulo.substring(0, m.range.first).trim()
        }
        return titulo.ifBlank { value.trim() }
    }

    /**
     * Limpa um título derivado de NOME DE ARQUIVO: numeração de faixa e sufixos de
     * formato/bitrate ("02 Get Back To The Bible(m4a 128k)" -> "Get Back To The Bible").
     * Não usar em títulos de metadados confiáveis: "02 Ghosts I" e "Song (2011)" são legítimos.
     */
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
        return withoutJunk
            .replaceFirst(trackLabelPattern, "")
            .replaceFirst(punctuatedTrackPattern, "")
            .replaceFirst(paddedTrackPattern, "")
            .replace(espacos, " ").trim()
            .ifBlank { normalized }
    }

    /**
     * Marcacao do video, nao da musica: "(HQ)", "(Official Music Video)". So o grupo inteiro
     * feito dessas palavras; "(Live)" e "(Remastered 2011)" dizem qual gravacao e ficam.
     */
    private val palavrasDeVideo = setOf(
        "official", "oficial", "music", "video", "vídeo", "videoclipe", "clipe", "lyric", "lyrics",
        "letra", "legendado", "legendada", "audio", "áudio", "visualizer", "hd", "hq", "4k", "1080p", "720p",
    )

    /** Tenta adivinhar o artista a partir do título: "Linkin Park - Numb" -> "Linkin Park". */
    fun guessArtistFromTitle(title: String): String? = parteDoTitulo(title) { it.first() }

    fun guessAlbumFromTitle(title: String): String? = parteDoTitulo(title) { it[1] }

    /** Lado [escolher] do primeiro separador presente no título, se for um nome aproveitável. */
    private fun parteDoTitulo(title: String, escolher: (List<String>) -> String): String? {
        val normalizedTitle = normalizeMetadataText(title)
        return artistSeparators.firstNotNullOfOrNull { separator ->
            if (separator !in normalizedTitle) return@firstNotNullOfOrNull null
            escolher(normalizedTitle.split(separator, limit = 2)).trim()
                .takeIf { !isUnknownMetadata(it) && it.length >= 2 }
                ?.let(::toTitleCase)
        }
    }

    /**
     * O item ainda precisa do enriquecimento? Campo preenchido não basta: título que
     * [cleanFilenameTitle] muda ainda é nome de arquivo. Título legítimo não muda, senão
     * todo scan reprocessaria a biblioteca e martelaria o MusicBrainz.
     */
    fun needsMetadataRepair(
        title: String?,
        artist: String?,
        album: String?,
        hasArtwork: Boolean
    ): Boolean {
        if (!hasArtwork || isUnknownMetadata(title) || isUnknownMetadata(artist) || isUnknownMetadata(album)) {
            return true
        }
        val atual = title.orEmpty().trim()
        return cleanFilenameTitle(atual) != atual
    }

    /**
     * Marca de versao ao vivo: "(MTV Unplugged)", "[Live]", "- Ao Vivo". So entre
     * parenteses/colchetes ou depois de " - ": "Live and Let Die" e titulo, nao marca.
     */
    private val palavraAoVivo = Regex("""\b(mtv unplugged|unplugged|live|ao vivo|en vivo|acústico|acustico)\b""", RegexOption.IGNORE_CASE)
    private val grupoAoVivo = Regex("""\s*[(\[]([^)\]]*)[)\]]""")
    private val segmentoAoVivo = Regex("""\s+-\s+([^-]+)$""")

    /** O texto da marca ao vivo ("MTV Unplugged"), ou null se o titulo nao tem. */
    fun marcaDeAoVivo(title: String?): String? {
        if (title.isNullOrBlank()) return null
        val grupos = grupoAoVivo.findAll(title).map { it.groupValues[1] } +
            listOfNotNull(segmentoAoVivo.find(title)?.groupValues?.get(1))
        return grupos.firstOrNull { palavraAoVivo.containsMatchIn(it) }?.trim()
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
     * Forma canonica para comparar titulo/artista entre fontes. O MusicBrainz mistura
     * apostrofo U+2019 com ASCII e alterna a caixa; o YouTube traz sempre ASCII.
     */
    fun normalizeForMatch(value: String): String =
        composto(apostrofoAscii(value)).replace(hifens, "-").lowercase()

    // Hifen tipografico (U+2010..U+2015, U+2212) vira "-": o MusicBrainz grava "Hell‐Cat" com U+2010.
    private val hifens = Regex("[‐-―−]")

    /** Acento decomposto ("a" + U+0301) vira o caractere unico: igual na tela, diferente para a busca. */
    fun composto(value: String): String = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFC)

    /**
     * Nome de arquivo trocou o apostrofo por espaco ("Let s Rock", "Don t Believe Her").
     * So as contracoes conhecidas: "Plan B" e "Vitamin D" ficam.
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
     * Forma de comparar titulos de gravacao: alem de [normalizeForMatch], hifen vale espaco
     * ("meia-noite" x "meia noite") e "&" vale "and" ("Benny & Sue" x "Benny And Sue").
     */
    fun chaveDeTitulo(value: String): String =
        normalizeForMatch(value).replace("&", " and ").replace('-', ' ').replace(espacos, " ").trim()

    /** Acento agudo, crase e aspas tipograficas usados como apostrofo viram ASCII ("He´s My Life"). */
    fun apostrofoAscii(value: String): String = value.replace(apostrofos, "'")

    private val apostrofos = Regex("[´`‘’]")

    /**
     * Tira do comeco (e do fim) do titulo os pedacos "X - " em que X e o artista ou album
     * da faixa: nome de arquivo antigo virou titulo em 48 faixas e o MusicBrainz nao achava
     * nada. Pedaco que nao bate fica: "Love - Pt. 2" e nome de musica.
     */
    fun tituloSemPrefixos(
        title: String,
        artist: String?,
        album: String?,
        outrosNomes: Collection<String> = emptyList(),
    ): String {
        // "\"Coming Home\" - Album \"High Gear\" - Artist \"Whitecross\"": video rotulado.
        tituloRotulado.matchEntire(title.trim())?.let { return it.groupValues[1].trim() }

        val doArtista = artist?.let { chaveDeArtista(it) }.orEmpty()
        // outrosNomes: variacoes do artista ("Rez Band"). Generica ("Band") nao conta: "Band - Of Gold" e musica.
        val conhecidos = listOfNotNull(artist, album).map { chaveDeArtista(it) }.filter { it.isNotEmpty() } +
            outrosNomes.map { chaveDeArtista(it) }.filter { it.length >= 3 && it !in nomesGenericos }
        // "Racionais - ..." com o artista "Racionais Mc": o nome curto tambem e a banda.
        // So nessa direcao: "Queen of Hearts" nao e o Queen.
        fun ehConhecido(parte: String): Boolean {
            val chave = chaveDeArtista(parte)
            return chave in conhecidos || (chave.length >= 3 && doArtista.startsWith("$chave "))
        }
        // "Whitecross- Frank": o hifen colado tambem separa; "Spider-Man" nao.
        val partes = title.split(separadorDeTitulo).toMutableList()
        while (partes.size > 1 && ehConhecido(partes.first())) partes.removeAt(0)
        // "Crime vai e vem - Racionais Mcs": a banda tambem vem no fim.
        while (partes.size > 1 && ehConhecido(partes.last())) partes.removeAt(partes.lastIndex)
        return partes.joinToString(" - ").trim()
    }

    private val nomesGenericos = setOf("band", "banda", "group", "grupo")

    private val separadorDeTitulo = Regex("""\s*-\s+""")
    private val tituloRotulado = Regex(
        """^"?(.+?)"?\s+-\s+Album\s+"?.+?"?\s+-\s+Artist\s+"?.+?"?$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Forma de comparar nomes de artista entre YouTube, tag antiga e MusicBrainz: sem "The",
     * sem apostrofo/ponto e sem o "s" final de cada palavra ("Racionais Mc" = "Racionais MC’s").
     */
    fun chaveDeArtista(nome: String): String =
        normalizeForMatch(nome.trim()).removePrefix("the ")
            .replace(Regex("['.]"), "")
            .split(espacos)
            .filter { it.isNotEmpty() }
            .joinToString(" ") { it.removeSuffix("s") }

    /** Remove o prefixo "Artista - " ignorando caixa ("WHITECROSS - ..." seguia inteiro para a query). */
    fun stripArtistPrefix(title: String, artist: String): String {
        if (artist.isBlank()) return title
        val prefix = "${artist.trim()} - "
        return if (title.startsWith(prefix, ignoreCase = true)) title.substring(prefix.length).trim() else title
    }

    /**
     * Converte sentinelas de "sem artista" ("Unknown") em string vazia: viravam
     * `artist:"Unknown"` na query do MusicBrainz e o arquivo ficava sem album, ano e capa.
     */
    fun sanitizeArtist(value: String?): String {
        val trimmed = (value ?: "").trim()
        if (isUnknownMetadata(trimmed)) return ""
        // Nome de canal ("Banda - Topic", "BandaVEVO") nao e artista nem casa no MusicBrainz.
        return trimmed.replace(youtubeChannelSuffix, "").trim().ifEmpty { trimmed }
    }

    private val youtubeChannelSuffix = Regex("""(?:\s+-\s+Topic|\s*VEVO)$""", RegexOption.IGNORE_CASE)

    fun isUnknownMetadata(value: String?): Boolean {
        val normalized = (value ?: "").trim().lowercase()
        return normalized.isEmpty() || normalized in baseUnknownValues
    }

    /**
     * Title Case ("numb" -> "Numb"), só em palavra que veio inteira em minúsculas: o guard
     * antigo fazia "AC/DC" virar "Ac/dc" e "MGMT" virar "Mgmt".
     */
    fun toTitleCase(input: String): String {
        if (input.isBlank()) return input
        return input.split(" ").joinToString(" ") { word ->
            val firstChar = word.firstOrNull()
            if (firstChar != null && firstChar.isLowerCase() && word.none { it.isUpperCase() }) {
                word.replaceFirstChar { it.titlecase() }
            } else {
                word
            }
        }
    }
}
