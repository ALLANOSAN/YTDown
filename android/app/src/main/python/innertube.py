"""Caminho rapido do download: um POST direto ao youtubei/v1/player.

O extract_info do yt-dlp leva ~3 s por musica em 8 pedidos (pagina, player JS, desafio
JS, clientes tv/visionos). Um pedido direto ao player de um cliente que devolve URL pronta
leva ~0,2 s (medido em 24/12/2026). Nada aqui fixa versao, User-Agent nem politica de
cliente: tudo e lido do INNERTUBE_CLIENTS do yt-dlp CARREGADO, que o app atualiza em runtime
(runtime.py). Cada update do yt-dlp atualiza tambem este caminho.

Qualquer duvida (status diferente de OK, formato com signatureCipher ou sem URL, erro de
rede) devolve None e o download segue pelo yt-dlp, que continua sendo a referencia.

As decisoes ficam em funcoes puras (ordem_dos_clientes, montar_pedido, motivo_da_recusa,
escolher_formato, montar_info), testadas com respostas reais gravadas em
tests/respostas_do_player/. So buscar_info faz rede, e o POST e injetavel.
"""
import copy
import importlib
import json
import re
import urllib.parse
import urllib.request

from logger import ChaquopyLogger

_TEMPO_LIMITE = 15
# O http_chunk_size que o yt-dlp poe em todo formato https do YouTube (CHUNK_SIZE = 10 << 20,
# local em _video.py): o googlevideo estrangula pedido Range maior.
_TETO_POR_PEDIDO = 10 << 20
_ID_DO_VIDEO = re.compile(r"(?:[?&]v=|youtu\.be/|/shorts/|/embed/|/live/)([0-9A-Za-z_-]{11})(?![0-9A-Za-z_-])")
# Formato que ja vem pronto em cada codec, a mesma preferencia de download._formato_de_audio.
_PRONTO = {"m4a": "audio/mp4", "aac": "audio/mp4", "opus": "audio/webm"}


def resumo_do_token(token):
    """No maximo 6 caracteres do token vao para o log."""
    return f"{token[:6]}…" if token else "-"


def ler_credencial(texto):
    """JSON do Kotlin ({visitor_data, po_token_gvs, po_token_player}) -> dict, ou None.

    Sem nenhum dos dois tokens nao ha credencial: o download fica igual ao de sempre.
    """
    if not texto:
        return None
    try:
        dados = json.loads(texto)
    except (TypeError, ValueError):
        ChaquopyLogger.debug("Credencial do YouTube ilegivel; ignorando", category="NETWORK")
        return None
    if not isinstance(dados, dict):
        return None
    credencial = {chave: (dados.get(chave) or None) for chave in ("visitor_data", "po_token_gvs", "po_token_player")}
    if not (credencial["po_token_gvs"] or credencial["po_token_player"]):
        return None
    return credencial


def id_do_video(url):
    achado = _ID_DO_VIDEO.search(url or "")
    return achado.group(1) if achado else None


# Marca posta em cada cliente por clientes_do_yt_dlp: o token da WebView vale para ele?
ACEITA_TOKEN_WEB = "_YTDOWN_ACEITA_TOKEN_WEB"


def clientes_do_yt_dlp(modulo):
    """INNERTUBE_CLIENTS do pacote yt-dlp carregado (o atualizado em runtime, se houver), ou {}.

    Cada cliente vem numa copia rasa com ACEITA_TOKEN_WEB: o token da WebView e um WebPO
    (BotGuard da web) e so vale para os clientes do WEBPO_CLIENTS do yt-dlp (WEB, MWEB,
    TVHTML5...); para android/ios ele nao prova nada. Sem a lista, nenhum cliente recebe token.
    """
    try:
        pacote = modulo.__name__
        clientes = importlib.import_module(f"{pacote}.extractor.youtube._base").INNERTUBE_CLIENTS
        if not isinstance(clientes, dict):
            return {}
    except Exception as e:
        ChaquopyLogger.debug(f"Clientes do yt-dlp indisponiveis ({e})", category="NETWORK")
        return {}
    try:
        webpo = set(importlib.import_module(f"{pacote}.extractor.youtube.pot.utils").WEBPO_CLIENTS)
    except Exception as e:
        ChaquopyLogger.debug(f"WEBPO_CLIENTS indisponivel ({e}); token nao vai para nenhum cliente", category="NETWORK")
        webpo = set()
    return {
        nome: {**cfg, ACEITA_TOKEN_WEB: _nome_do_cliente(cfg) in webpo}
        for nome, cfg in clientes.items() if isinstance(cfg, dict)
    }


def _nome_do_cliente(cfg):
    return ((cfg.get("INNERTUBE_CONTEXT") or {}).get("client") or {}).get("clientName")


def _politica_gvs_https(cfg):
    # A chave e o enum StreamingProtocol do proprio yt-dlp; comparar pelo valor evita importa-lo.
    for protocolo, politica in (cfg.get("GVS_PO_TOKEN_POLICY") or {}).items():
        if getattr(protocolo, "value", protocolo) == "https":
            return politica
    return None


def _pede(politica):
    return bool(politica and (politica.required or politica.recommended))


def _token_para(cfg, credencial, chave):
    """O token [chave] da credencial, se ele vale para este cliente (WebPO); senao None."""
    return credencial.get(chave) if cfg.get(ACEITA_TOKEN_WEB) else None


def _exige_gvs(cfg, credencial):
    """Igual ao gvs_pot_required do yt-dlp (sem o caso premium: o pedido e anonimo)."""
    politica = _politica_gvs_https(cfg)
    if not (politica and politica.required):
        return False
    return not (politica.not_required_with_player_token and _token_para(cfg, credencial, "po_token_player"))


def _usa_token_de_player(cfg, credencial):
    return bool(_token_para(cfg, credencial, "po_token_player")) and _pede(cfg.get("PLAYER_PO_TOKEN_POLICY"))


def _pot_para(cfg, credencial):
    """Token GVS que vai como `pot` na URL: so para cliente WebPO cuja politica pede um."""
    return _token_para(cfg, credencial, "po_token_gvs") if _pede(_politica_gvs_https(cfg)) else None


def ordem_dos_clientes(clientes, credencial):
    """Clientes a tentar, na ordem.

    Entra so quem da URL pronta sem JS (REQUIRE_JS_PLAYER falso: web/mweb/tv mandam
    signatureCipher e o desafio `n`, que o aparelho nao resolve sem motor de JavaScript),
    sem login (REQUIRE_AUTH) e cuja politica de GVS a credencial satisfaz -- contando so
    o token que vale para o cliente (ACEITA_TOKEN_WEB).

    Com o yt-dlp 2026.12.12 isso da ios_producer e visionos, que nao exigem token: medido em
    24/12/2026, ios_producer devolveu o 140 com URL direta sem token. android/ios/android_vr
    exigem um token de app (nao WebPO) e saem; os clientes WebPO (web, mweb, tv) exigem JS e
    saem tambem. Se uma versao futura tiver cliente WebPO sem JS, ele entra sozinho, depois
    dos que nao exigem token. Dentro de cada grupo vale a prioridade do proprio yt-dlp.
    """
    credencial = credencial or {}
    candidatos = []
    for posicao, (nome, cfg) in enumerate(clientes.items()):
        if nome.startswith("_") or not isinstance(cfg, dict) or "INNERTUBE_CONTEXT" not in cfg:
            continue
        if cfg.get("REQUIRE_JS_PLAYER", True) or cfg.get("REQUIRE_AUTH"):
            continue
        if _exige_gvs(cfg, credencial) and not _token_para(cfg, credencial, "po_token_gvs"):
            continue
        politica = _politica_gvs_https(cfg)
        precisa_de_token = bool(politica and politica.required)
        candidatos.append((precisa_de_token, -(cfg.get("priority") or 0), posicao, nome))
    return [nome for *_, nome in sorted(candidatos)]


def montar_pedido(cfg, video_id, credencial):
    """(url, corpo, cabecalhos) do POST ao player, como o _extract_player_response do yt-dlp."""
    credencial = credencial or {}
    contexto = copy.deepcopy(cfg["INNERTUBE_CONTEXT"])
    cliente = contexto.setdefault("client", {})
    cliente.update({"hl": "en", "timeZone": "UTC", "utcOffsetMinutes": 0})
    visitante = credencial.get("visitor_data")
    if visitante:
        cliente["visitorData"] = visitante

    corpo = {
        "context": contexto,
        "videoId": video_id,
        "playbackContext": {"contentPlaybackContext": {"html5Preference": "HTML5_PREF_WANTS"}},
        "contentCheckOk": True,
        "racyCheckOk": True,
    }
    if cfg.get("PLAYER_PARAMS"):
        corpo["params"] = cfg["PLAYER_PARAMS"]
    if _usa_token_de_player(cfg, credencial):
        corpo["serviceIntegrityDimensions"] = {"poToken": credencial["po_token_player"]}

    host = cfg.get("INNERTUBE_HOST") or "www.youtube.com"
    cabecalhos = {
        "Content-Type": "application/json",
        "X-YouTube-Client-Name": str(cfg.get("INNERTUBE_CONTEXT_CLIENT_NAME")),
        "X-YouTube-Client-Version": cliente.get("clientVersion", ""),
        "Origin": f"https://{host}",
    }
    if cliente.get("userAgent"):
        cabecalhos["User-Agent"] = cliente["userAgent"]
    if visitante:
        cabecalhos["X-Goog-Visitor-Id"] = visitante
    return f"https://{host}/youtubei/v1/player?prettyPrint=false", corpo, cabecalhos


def motivo_da_recusa(resposta, video_id):
    """Por que a resposta nao serve (texto para o log), ou None se serve."""
    status = (resposta.get("playabilityStatus") or {})
    if status.get("status") != "OK":
        return f"{status.get('status')}: {status.get('reason') or ''}".strip()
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


def _postar(url, corpo, cabecalhos, contexto_ssl=None):
    pedido = urllib.request.Request(url, data=json.dumps(corpo).encode("utf-8"), headers=cabecalhos, method="POST")
    with urllib.request.urlopen(pedido, timeout=_TEMPO_LIMITE, context=contexto_ssl) as resposta:
        return json.loads(resposta.read().decode("utf-8"))


def tem_anuncio(resposta):
    """A resposta traz anuncio (adPlacements/adSlots)? Com anuncio antes do video o
    googlevideo devolve 403 ate ele acabar."""
    return bool(resposta.get("adPlacements") or resposta.get("adSlots"))


def _prazo(resposta, video_id, nome, prazo_do_anuncio):
    """(available_at, motivo da recusa). O calculo e o do yt-dlp carregado
    (_get_available_at_timestamp): sem ele, resposta com anuncio e recusada, porque nao
    da para saber quanto esperar e as partes levariam 403."""
    if prazo_do_anuncio is None:
        return None, ("anuncio na resposta e sem como calcular a espera" if tem_anuncio(resposta) else None)
    try:
        return prazo_do_anuncio(resposta, video_id, nome), None
    except Exception as e:
        return None, f"calculo da espera do anuncio falhou ({type(e).__name__}: {e})"


def buscar_info(video_id, credencial, clientes, codec, postar=None, contexto_ssl=None, prazo_do_anuncio=None):
    """Tenta os clientes de ordem_dos_clientes ate um devolver o audio com URL pronta.

    [prazo_do_anuncio](resposta, video_id, cliente) -> timestamp: o
    _get_available_at_timestamp do extrator do yt-dlp; vai como available_at no formato.
    Devolve a info para o process_ie_result, ou None (motivo de cada cliente no log de debug).
    """
    if not video_id or not clientes:
        return None
    credencial = credencial or {}
    postar = postar or (lambda url, corpo, cab: _postar(url, corpo, cab, contexto_ssl))
    ordem = ordem_dos_clientes(clientes, credencial)
    ChaquopyLogger.debug(
        f"Caminho rapido {video_id}: clientes {ordem}, gvs={resumo_do_token(credencial.get('po_token_gvs'))}, "
        f"player={resumo_do_token(credencial.get('po_token_player'))}", category="NETWORK")
    for nome in ordem:
        cfg = clientes[nome]
        try:
            url, corpo, cabecalhos = montar_pedido(cfg, video_id, credencial)
            resposta = postar(url, corpo, cabecalhos)
        except Exception as e:
            ChaquopyLogger.debug(f"Caminho rapido {nome}: pedido falhou ({type(e).__name__}: {e})", category="NETWORK")
            continue
        motivo = motivo_da_recusa(resposta if isinstance(resposta, dict) else {}, video_id)
        if motivo:
            ChaquopyLogger.debug(f"Caminho rapido {nome}: {motivo}", category="NETWORK")
            continue
        disponivel_em, motivo = _prazo(resposta, video_id, nome, prazo_do_anuncio)
        if motivo:
            ChaquopyLogger.debug(f"Caminho rapido {nome}: {motivo}", category="NETWORK")
            continue
        formato = escolher_formato(resposta, codec)
        if not formato:
            ChaquopyLogger.debug(
                f"Caminho rapido {nome}: nenhum audio {codec} com URL direta ({resumo_dos_formatos(resposta)})",
                category="NETWORK")
            continue
        try:
            info = montar_info(resposta, formato, cfg["INNERTUBE_CONTEXT"].get("client", {}).get("userAgent"),
                               _pot_para(cfg, credencial), disponivel_em)
        except Exception as e:
            ChaquopyLogger.debug(f"Caminho rapido {nome}: resposta estranha ({e})", category="NETWORK")
            continue
        ChaquopyLogger.info(
            f"Caminho rapido: {nome} deu o formato {formato['itag']} (pot={'sim' if _pot_para(cfg, credencial) else 'nao'}, "
            f"player={'sim' if _usa_token_de_player(cfg, credencial) else 'nao'}; {resumo_dos_formatos(resposta)})",
            category="NETWORK")
        return info
    return None


def argumentos_do_extrator(credencial, clientes):
    """extractor_args para a volta ao yt-dlp: {"youtube": {"po_token": [...], "visitor_data": [...]}}.

    Formato documentado do yt-dlp: "CLIENTE.CONTEXTO+TOKEN". Token so para cliente WebPO cuja
    politica o pede (o yt-dlp usa o token do config sempre que o acha, mesmo onde nao pede).
    Nunca player_client: quem escolhe o cliente continua sendo o yt-dlp (ver CLAUDE.md).
    """
    if not credencial:
        return {}
    tokens = []
    for nome, cfg in clientes.items():
        if nome.startswith("_") or not isinstance(cfg, dict):
            continue
        if _pot_para(cfg, credencial):
            tokens.append(f"{nome}.gvs+{credencial['po_token_gvs']}")
        if _usa_token_de_player(cfg, credencial):
            tokens.append(f"{nome}.player+{credencial['po_token_player']}")
    argumentos = {}
    if tokens:
        argumentos["po_token"] = tokens
    if credencial.get("visitor_data"):
        argumentos["visitor_data"] = [credencial["visitor_data"]]
    return {"youtube": argumentos} if argumentos else {}
