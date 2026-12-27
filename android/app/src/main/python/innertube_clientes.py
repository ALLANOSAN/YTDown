"""Credencial, tokens e clientes do caminho rápido do YouTube (innertube).

Lê o INNERTUBE_CLIENTS do yt-dlp carregado (o atualizado em runtime, se houver), decide a ordem
dos clientes conforme a credencial (WebPO nos clientes web, integridade Android nos de app), monta
o pedido ao youtubei/v1/player e os extractor_args da volta ao yt-dlp. innertube.py reexporta
tudo para manter a API e os pontos de patch.
"""
from collections import OrderedDict
import copy
import importlib
import json
import threading

from logger import ChaquopyLogger


def resumo_do_token(token):
    """No maximo 6 caracteres do token vao para o log."""
    return f"{token[:6]}…" if token else "-"


def ler_credencial(texto):
    """JSON do Kotlin ({visitor_data, po_token_gvs, po_token_player, po_token_android}) -> dict, ou None.

    Sem nenhum dos tokens nao ha credencial: o download fica igual ao de sempre.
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
    credencial = {chave: (dados.get(chave) or None) for chave in
                  ("visitor_data", "po_token_gvs", "po_token_player", "po_token_android")}
    if not (credencial["po_token_gvs"] or credencial["po_token_player"] or credencial["po_token_android"]):
        return None
    return credencial


# Marcas postas em cada cliente por clientes_do_yt_dlp: qual token de player vale para ele?
# O token da WebView e um WebPO (BotGuard da web) e so vale para os clientes do WEBPO_CLIENTS
# (WEB, MWEB, TVHTML5...); nos clientes de app (ANDROID, ANDROID_VR, IOS...) o player PO token e
# o de integridade Android (DroidGuard), gerado pelo getPoIntegrityToken.
ACEITA_TOKEN_WEB = "_YTDOWN_ACEITA_TOKEN_WEB"
ACEITA_TOKEN_ANDROID = "_YTDOWN_ACEITA_TOKEN_ANDROID"


def clientes_do_yt_dlp(modulo):
    """INNERTUBE_CLIENTS do pacote yt-dlp carregado (o atualizado em runtime, se houver), ou {}.

    Cada cliente vem numa copia rasa com as marcas de aceitacao: o token WebPO para os clientes
    do WEBPO_CLIENTS do yt-dlp e o de integridade Android para os demais (os clientes de app).
    Sem a lista, nenhum cliente recebe token.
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
        webpo = None
    return {
        nome: {
            **cfg,
            ACEITA_TOKEN_WEB: webpo is not None and _nome_do_cliente(cfg) in webpo,
            ACEITA_TOKEN_ANDROID: webpo is not None and _nome_do_cliente(cfg) not in webpo,
        }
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


def _token_de_player(cfg, credencial):
    """O token de player que vale para este cliente, ou None.

    Cliente WebPO: o WebPO do video (BotGuard). Cliente de app: o de integridade Android
    (DroidGuard), amarrado ao visitorData em vez do video.
    """
    if cfg.get(ACEITA_TOKEN_WEB):
        return credencial.get("po_token_player")
    if cfg.get(ACEITA_TOKEN_ANDROID):
        return credencial.get("po_token_android")
    return None


def _usa_token_de_player(cfg, credencial):
    return bool(_token_de_player(cfg, credencial)) and _pede(cfg.get("PLAYER_PO_TOKEN_POLICY"))


def _exige_gvs(cfg, credencial):
    """Igual ao gvs_pot_required do yt-dlp (sem o caso premium: o pedido e anonimo)."""
    politica = _politica_gvs_https(cfg)
    if not (politica and politica.required):
        return False
    return not (politica.not_required_with_player_token and _usa_token_de_player(cfg, credencial))


def _pot_para(cfg, credencial):
    """Token GVS que vai como `pot` na URL: so para cliente WebPO cuja politica pede um."""
    return _token_para(cfg, credencial, "po_token_gvs") if _pede(_politica_gvs_https(cfg)) else None


def ordem_dos_clientes(clientes, credencial):
    """Clientes a tentar, na ordem.

    Entra so quem da URL pronta sem JS (REQUIRE_JS_PLAYER falso: web/mweb/tv mandam
    signatureCipher e o desafio `n`, que o aparelho nao resolve sem motor de JavaScript),
    sem login (REQUIRE_AUTH) e cuja politica de GVS a credencial satisfaz -- contando so
    o token que vale para o cliente (WebPO nos clientes WebPO, integridade Android nos de app).

    Com o yt-dlp 2026.12.12 isso da ios_producer e visionos, que nao exigem token: medido em
    24/12/2026, ios_producer devolveu o 140 com URL direta sem token. android/ios/android_vr
    exigem um token de app e so entram com o token de integridade Android (ou, sem exigir,
    quando ele esta em cache); os clientes WebPO (web, mweb, tv) exigem JS e saem tambem. Se
    uma versao futura tiver cliente WebPO sem JS, ele entra sozinho, depois dos que nao exigem
    token. Dentro de cada grupo vale a prioridade do proprio yt-dlp.
    """
    credencial = credencial or {}
    candidatos = []
    for posicao, (nome, cfg) in enumerate(clientes.items()):
        if nome.startswith("_") or not isinstance(cfg, dict) or "INNERTUBE_CONTEXT" not in cfg:
            continue
        if cfg.get("REQUIRE_JS_PLAYER", True) or cfg.get("REQUIRE_AUTH"):
            continue
        if _exige_gvs(cfg, credencial) and not _pot_para(cfg, credencial):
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
        corpo["serviceIntegrityDimensions"] = {"poToken": _token_de_player(cfg, credencial)}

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


class CacheDeClientes:
    """Clientes que ja deram certo, por (video, codec): o LruCache(50) do SnapTube (o.C8108ve0).

    Como no sites/a.java, o cliente vencedor vai para a frente da ordem na proxima tentativa; o
    resto da ordem continua igual, entao se ele falhar o proximo assume.
    """

    def __init__(self, tamanho=50):
        self._tamanho = tamanho
        self._vencedores = OrderedDict()
        self._trava = threading.Lock()

    def lembrar(self, chave, nome):
        with self._trava:
            self._vencedores.pop(chave, None)
            self._vencedores[chave] = nome
            while len(self._vencedores) > self._tamanho:
                self._vencedores.popitem(last=False)

    def preferido(self, chave):
        with self._trava:
            return self._vencedores.get(chave)

    def limpar(self):
        with self._trava:
            self._vencedores.clear()


CACHE_DE_CLIENTES = CacheDeClientes()


def ordenar_com_preferido(ordem, preferido):
    """Poe o cliente que ja funcionou para este video na frente; o resto fica igual."""
    if preferido and preferido in ordem:
        return [preferido] + [nome for nome in ordem if nome != preferido]
    return list(ordem)


def _para_yt_dlp(token):
    """O yt-dlp valida o po_token do extractor_args em base64 url-safe: sem padding da
    binascii.Error e o token e ignorado. O token de integridade sai do Kotlin sem padding (Base64 11)."""
    if not token:
        return token
    return token + "=" * (-len(token) % 4)


def argumentos_do_extrator(credencial, clientes):
    """extractor_args para a volta ao yt-dlp: {"youtube": {"po_token": [...], "visitor_data": [...]}}.

    Formato documentado do yt-dlp: "CLIENTE.CONTEXTO+TOKEN". Token so para cliente cuja politica o
    pede: GVS nos WebPO (o token de GVS e WebPO), player WebPO nos WebPO e integridade Android nos
    clientes de app (o yt-dlp o usa como player token do cliente). Nunca player_client: quem
    escolhe o cliente continua sendo o yt-dlp (ver CLAUDE.md).
    """
    if not credencial:
        return {}
    tokens = []
    for nome, cfg in clientes.items():
        if nome.startswith("_") or not isinstance(cfg, dict):
            continue
        if _pot_para(cfg, credencial):
            tokens.append(f"{nome}.gvs+{_para_yt_dlp(credencial['po_token_gvs'])}")
        if _usa_token_de_player(cfg, credencial):
            tokens.append(f"{nome}.player+{_para_yt_dlp(_token_de_player(cfg, credencial))}")
    argumentos = {}
    if tokens:
        argumentos["po_token"] = tokens
    if credencial.get("visitor_data"):
        argumentos["visitor_data"] = [credencial["visitor_data"]]
    return {"youtube": argumentos} if argumentos else {}
