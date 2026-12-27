"""Leitura da resposta do youtubei/v1/player e montagem da info no formato do yt-dlp.

Funções puras: de onde veio o vídeo (id_do_video), recusa/bot-check, escolha do formato de
áudio, descrição auto-gerada das faixas "Artista - Topic" e montagem da info que o
YoutubeDL.process_ie_result aceita. innertube.py reexporta tudo para manter a API e os pontos de patch.
"""
import re
import urllib.parse

_ID_DO_VIDEO = re.compile(r"(?:[?&]v=|youtu\.be/|/shorts/|/embed/|/live/)([0-9A-Za-z_-]{11})(?![0-9A-Za-z_-])")
# Formato que ja vem pronto em cada codec, a mesma preferencia de download._formato_de_audio.
_PRONTO = {"m4a": "audio/mp4", "aac": "audio/mp4", "opus": "audio/webm"}
# O http_chunk_size que o yt-dlp poe em todo formato https do YouTube (CHUNK_SIZE = 10 << 20,
# local em _video.py): o googlevideo estrangula pedido Range maior.
_TETO_POR_PEDIDO = 10 << 20


def id_do_video(url):
    achado = _ID_DO_VIDEO.search(url or "")
    return achado.group(1) if achado else None


# Mensagens localizadas de bot-check do YouTube: as mesmas do o.C2521Qu do SnapTube. O YouTube
# nao devolve um codigo nesse caso, devolve a frase no reason do playabilityStatus.
_MENSAGENS_DE_BOT_CHECK = (
    "请登录，以便我们确认你不是聊天机器人",
    "Sign in to confirm you’re not a bot",
    "يُرجى تسجيل الدخول لتأكيد أنّك لست روبوت دردشة",
    "Faça login para confirmar que você não é um bot",
    "Inicia sesión para confirmar que no eres un bot",
    "Connectez-vous pour confirmer que vous n'êtes pas un robot",
    "Login untuk mengonfirmasi bahwa Anda bukan bot",
    "Bot olmadığınızı doğrulamak için oturum açın",
    "Bot olmadığınızı hesaba girməklə sübut edin",
    "Войдите в аккаунт, чтобы подтвердить, что вы не бот",
    "ลงชื่อเข้าใช้เพื่อยืนยันว่าคุณไม่ใช่บ็อต",
)
# O apostrofo tipografico e o reto variam no mesmo motivo; normaliza os dois.
_MENSAGENS_DE_BOT_CHECK_NORMALIZADAS = frozenset(
    m.replace("'", "’").strip().lower() for m in _MENSAGENS_DE_BOT_CHECK)
# Tipo clientName dos clientes que o SnapTube vigia alem da frase (BOT_DETECT_TYPES).
CLIENTES_QUE_DETECTAM_BOT = frozenset({"WEB", "WEB_SAFARI", "MWEB", "WEB_EMBEDDED_PLAYER", "IOS", "ANDROID"})


def _mensagem_de_bot_check(texto):
    return isinstance(texto, str) and texto.replace("'", "’").strip().lower() in _MENSAGENS_DE_BOT_CHECK_NORMALIZADAS


def frase_de_bot_check(texto):
    """A mensagem localizada de bot-check presente em [texto], ou None.

    Serve para o log do yt-dlp, que chega como frase inteira ("ERROR: [youtube] ... Sign in to
    confirm you're not a bot. Use --cookies..."), nao como o JSON do player. Devolve a frase
    conhecida (sem a URL nem o resto da linha) para o diagnostico persistido nao guardar
    enderecos do log.
    """
    if not isinstance(texto, str) or not texto:
        return None
    normalizado = " ".join(texto.replace("'", "’").strip().lower().split())
    for original in _MENSAGENS_DE_BOT_CHECK:
        if original.replace("'", "’").strip().lower() in normalizado:
            return original
    return None


def texto_de_bot_check(texto):
    """True quando [texto] traz uma das mensagens localizadas de bot-check do YouTube."""
    return frase_de_bot_check(texto) is not None


def eh_bot_check(resposta, cliente=None):
    """Bot-check como o isBotLoginRequired do SnapTube: motivo localizado, ou LOGIN_REQUIRED com
    errorScreen.playerErrorMessageRenderer.subreason.runs (mais de um run, sem link de login) nos
    clientes que ele vigia."""
    if not isinstance(resposta, dict):
        return False
    status = resposta.get("playabilityStatus")
    if not isinstance(status, dict):
        return False
    if _mensagem_de_bot_check(status.get("reason")):
        return True
    if cliente not in CLIENTES_QUE_DETECTAM_BOT or status.get("status") != "LOGIN_REQUIRED":
        return False
    erro = status.get("errorScreen")
    renderer = erro.get("playerErrorMessageRenderer") if isinstance(erro, dict) else None
    subreason = renderer.get("subreason") if isinstance(renderer, dict) else None
    runs = subreason.get("runs") if isinstance(subreason, dict) else None
    if not isinstance(runs, list) or len(runs) <= 1:
        return False
    return not any(
        isinstance(run, dict)
        and isinstance(run.get("navigationEndpoint"), dict)
        and "signInEndpoint" in run["navigationEndpoint"]
        for run in runs
    )


def motivo_da_recusa(resposta, video_id, cliente=None):
    """Por que a resposta nao serve (texto para o log), ou None se serve."""
    status = (resposta.get("playabilityStatus") or {})
    if status.get("status") != "OK":
        texto = f"{status.get('status')}: {status.get('reason') or ''}".strip()
        if eh_bot_check(resposta, cliente):
            return f"bot check ({texto})"
        return texto
    detalhes = resposta.get("videoDetails") or {}
    if detalhes.get("videoId") != video_id:
        return f"resposta de outro video ({detalhes.get('videoId')})"
    if detalhes.get("isLive") or detalhes.get("isPostLiveDvr"):
        return "video ao vivo"
    return None


def _mime(formato):
    return (formato.get("mimeType") or "").split(";")[0].strip()


def _codecs(formato):
    achado = re.search(r'codecs="([^"]+)"', formato.get("mimeType") or "")
    return achado.group(1) if achado else ""


def escolher_formato(resposta, codec):
    """O formato de audio que o app baixaria, so se vier com URL direta e tamanho; senao None.

    m4a/aac -> m4a pronto (140), opus -> opus pronto (251): sem ele, None, e o proximo
    cliente (ou o yt-dlp) resolve. Outros codecs (mp3, flac...) serao convertidos de
    qualquer jeito: vale o melhor audio. DRC so se nao houver o normal.
    """
    servem = []
    for f in (resposta.get("streamingData") or {}).get("adaptiveFormats") or []:
        if not _mime(f).startswith("audio/") or not f.get("url") or f.get("signatureCipher"):
            continue
        if f.get("drmFamilies") or f.get("targetDurationSec") or f.get("type") == "FORMAT_STREAM_TYPE_OTF":
            continue
        if not str(f.get("contentLength") or "").isdigit():
            continue
        pronto = _PRONTO.get(codec)
        if pronto and _mime(f) != pronto:
            continue
        if codec == "opus" and "opus" not in _codecs(f):
            continue
        servem.append(f)
    if not servem:
        return None
    return max(servem, key=lambda f: (not f.get("isDrc"), f.get("bitrate") or f.get("averageBitrate") or 0))


def resumo_dos_formatos(resposta):
    """O que o cliente mandou de audio, para o log decidir no aparelho quem serve."""
    dados = resposta.get("streamingData") or {}
    audios = [f for f in dados.get("adaptiveFormats") or [] if _mime(f).startswith("audio/")]
    com_url = sum(1 for f in audios if f.get("url"))
    cifra = sum(1 for f in audios if f.get("signatureCipher"))
    itags = ",".join(str(f.get("itag")) for f in audios)
    return (f"audio [{itags}]: {com_url} com url, {cifra} com signatureCipher, "
            f"{len(audios) - com_url - cifra} sem nada; sabr={'sim' if dados.get('serverAbrStreamingUrl') else 'nao'}")


def _com_pot(url, pot):
    if not pot:
        return url
    partes = urllib.parse.urlsplit(url)
    consulta = urllib.parse.parse_qsl(partes.query, keep_blank_values=True)
    consulta = [(k, v) for k, v in consulta if k != "pot"] + [("pot", pot)]
    return urllib.parse.urlunsplit(partes._replace(query=urllib.parse.urlencode(consulta)))


# Descricao que o YouTube Music gera para as faixas dos canais "Artista - Topic". Mesma
# expressao do yt-dlp (extractor/youtube/_video.py, "Youtube Music Auto-generated description").
_DESCRICAO_AUTO_GERADA = re.compile(
    r'''(?xs)
        (?:\n|^)(?P<track>[^\n·]+)\ ·\ (?P<artist>[^\n]+)\n+
        (?P<album>[^\n]+)\n+
        (?:℗\s*(?P<release_year>\d{4}))?
        (?:.+?\nReleased\ on\s*:\s*(?P<release_date>\d{4}-\d{2}-\d{2}))?
        (?:.+?\nArtist\s*:\s*(?P<clean_artist>[^\n]+)\n)?
        .+\nAuto-generated\ by\ YouTube\.\s*$
    ''')
_SUFIXO_TOPIC = " - Topic"


def campos_da_descricao(descricao):
    """track/artists/album/release_date/release_year da descricao auto-gerada do YouTube
    Music, do mesmo jeito que o yt-dlp le; {} se a descricao nao for dessas."""
    if not (descricao or "").strip().endswith("\nAuto-generated by YouTube."):
        return {}
    achado = _DESCRICAO_AUTO_GERADA.search(descricao)
    if not achado:
        return {}
    ano, data = achado.group("release_year"), achado.group("release_date")
    if data:
        data = data.replace("-", "")
        ano = ano or data[:4]
    limpo = achado.group("clean_artist")
    return {
        "track": achado.group("track").strip(),
        "artists": [limpo] if limpo else [a.strip() for a in achado.group("artist").split(" · ")],
        "album": achado.group("album").strip(),
        "release_date": data,
        "release_year": int(ano) if ano else None,
    }


def _sem_topic(autor):
    """"Scorpions - Topic" -> "Scorpions": o canal automatico do YouTube Music tem o nome do
    artista com esse sufixo, que ia parar na tag de artista."""
    if autor and autor.endswith(_SUFIXO_TOPIC):
        return autor[: -len(_SUFIXO_TOPIC)].strip() or autor
    return autor


def montar_info(resposta, formato, user_agent, pot, disponivel_em=None):
    """Info no formato que o YoutubeDL.process_ie_result aceita, com um formato so.

    Campos do formato iguais aos do process_format_stream do yt-dlp (container m4a_dash
    faz o download._corrigir_m4a_dash rodar o FixupM4a); o pot vai na URL como o yt-dlp faz.
    [disponivel_em] vira o available_at do formato: antes dele o googlevideo responde 403.
    """
    detalhes = resposta.get("videoDetails") or {}
    video_id = detalhes.get("videoId")
    mime = _mime(formato)
    ext = {"audio/mp4": "m4a", "audio/webm": "webm"}.get(mime, mime.split("/")[-1])
    acodec = _codecs(formato) or "unknown"
    taxa = formato.get("averageBitrate") or formato.get("bitrate")
    miniaturas = [
        {"url": t["url"], "width": t.get("width"), "height": t.get("height")}
        for t in (detalhes.get("thumbnail") or {}).get("thumbnails") or [] if t.get("url")
    ]
    # Como o yt-dlp: a maxresdefault, que a resposta do player nao lista (vem ate sddefault,
    # 640x480). Em jpg, nao no webp do yt-dlp: o MP4Cover so guarda JPEG e PNG.
    if video_id:
        miniaturas.append({"url": f"https://i.ytimg.com/vi/{video_id}/maxresdefault.jpg", "width": 1280, "height": 720})
    maior = max(miniaturas, key=lambda t: (t.get("width") or 0) * (t.get("height") or 0), default=None)
    item = {
        "format_id": str(formato["itag"]),
        "url": _com_pot(formato["url"], pot),
        "ext": ext,
        "acodec": acodec,
        "vcodec": "none",
        "container": f"{ext}_dash",
        "protocol": "https",
        "filesize": int(formato["contentLength"]),
        "tbr": taxa / 1000 if taxa else None,
        "abr": taxa / 1000 if taxa else None,
        "asr": int(formato["audioSampleRate"]) if str(formato.get("audioSampleRate") or "").isdigit() else None,
        "audio_channels": formato.get("audioChannels"),
        "http_headers": {"User-Agent": user_agent} if user_agent else {},
        "downloader_options": {"http_chunk_size": _TETO_POR_PEDIDO},
    }
    if disponivel_em:
        item["available_at"] = disponivel_em
    autor = _sem_topic(detalhes.get("author"))
    duracao = str(detalhes.get("lengthSeconds") or "")
    musica = campos_da_descricao(detalhes.get("shortDescription"))
    if musica:
        # O process_ie_result tambem juntaria artists em artist; o download le "artist" ja aqui.
        musica["artist"] = ", ".join(musica["artists"])
    return {
        **musica,
        "id": video_id,
        "title": detalhes.get("title"),
        "duration": int(duracao) if duracao.isdigit() else None,
        "uploader": autor,
        "channel": autor,
        "channel_id": detalhes.get("channelId"),
        "thumbnails": miniaturas,
        "thumbnail": maior["url"] if maior else None,
        "webpage_url": f"https://www.youtube.com/watch?v={video_id}",
        "original_url": f"https://www.youtube.com/watch?v={video_id}",
        "extractor": "youtube",
        "extractor_key": "Youtube",
        "live_status": "not_live",
        "formats": [item],
    }
