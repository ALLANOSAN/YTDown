"""Probe de disponibilidade antes de enfileirar.

Vídeos indisponíveis só falhavam no worker, um a um, com mensagem genérica. Este
probe roda extract_info rápido (process=False, ~1 s por URL, medido em 29/09/2026).
Só marca indisponível o que é DEFINITIVO; erro transitório ou desconhecido mantém
available=True e o worker decide.
"""
import json

from helpers import (
    _apply_cookies_file,
    _failure_payload,
    _is_retryable_network_error,
)
from logger import ChaquopyLogger
from runtime import _get_yt_dlp_module

_MOTIVOS_DEFINITIVOS = (
    (("sign in to confirm",), "YouTube exigiu login (bot-check) — importe cookies.txt"),
    (("private video",), "Vídeo privado"),
    (("deleted video",), "Vídeo excluído"),
    (("not available", "has been removed"), "Vídeo indisponível"),
)


def _motivo_indisponivel(mensagem):
    """Devolve o motivo em portugues, ou None se nao for caso definitivo."""
    texto = str(mensagem).lower()
    for trechos, motivo in _MOTIVOS_DEFINITIVOS:
        if any(trecho in texto for trecho in trechos):
            return motivo
    if "age" in texto and ("confirm" in texto or "restrict" in texto):
        return "Vídeo com restrição de idade"
    return None


def _sondar(ydl, url):
    try:
        ydl.extract_info(url, download=False, process=False)
        return {"url": url, "available": True, "reason": None}
    except Exception as e:
        transiente = _is_retryable_network_error(e)
        motivo = None if transiente else _motivo_indisponivel(str(e))
        if motivo is None:
            ChaquopyLogger.debug(
                f"Probe {'transiente' if transiente else 'inconclusivo'} para {url}: {e} — mantendo na fila",
                category="FLOW",
            )
            return {"url": url, "available": True, "reason": None}
        return {"url": url, "available": False, "reason": motivo}


def _fabrica_padrao(app_files_dir):
    ydl_opts = {
        "quiet": True,
        "no_warnings": True,
        # Probe é por URL individual: nunca expandir playlist aqui.
        "noplaylist": True,
        "socket_timeout": 20,
        "retries": 1,
        "http_headers": {
            "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        },
        # Sem player_client forçado: forçar ["android", "web"] fazia toda busca
        # falhar com "Requested format is not available" (sem PO token).
    }
    _apply_cookies_file(ydl_opts, app_files_dir)
    return _get_yt_dlp_module(app_files_dir).YoutubeDL(ydl_opts)


def check_availability(urls_json, app_files_dir=None, _ydl_factory=None):
    """Sonda disponibilidade de cada URL. Retorna JSON (padrao da fachada)."""
    try:
        urls = json.loads(urls_json) if isinstance(urls_json, str) else list(urls_json)
    except Exception:
        return json.dumps(_failure_payload("lista de URLs inválida", stage="check_availability_parse"))
    try:
        with (_ydl_factory or _fabrica_padrao)(app_files_dir) as ydl:
            resultados = [_sondar(ydl, url) for url in urls]
        return json.dumps({"success": True, "data": {"results": resultados}})
    except Exception as e:
        return json.dumps(_failure_payload(str(e), stage="check_availability", retryable=True))
