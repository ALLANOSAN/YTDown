"""Probe de disponibilidade antes de enfileirar.

Vídeos indisponíveis só falhavam no worker, um a um, com mensagem genérica. Este
probe roda extract_info rápido (process=False, ~1 s por URL, medido em 29/09/2026).
Só marca indisponível o que é DEFINITIVO; erro transitório ou desconhecido mantém
available=True e o worker decide.

Em paralelo desde 24/12/2026: um por vez custava ~0,6 s por vídeo no aparelho (~6 s
num álbum de 10) antes de a fila começar. Cada sondagem usa a SUA instância do
YoutubeDL — ela guarda estado (opener, cookiejar, cache) e não é segura entre threads.
"""
import copy
import json
from concurrent.futures import ThreadPoolExecutor

from helpers import (
    _apply_cookies_file,
    _failure_payload,
    _is_retryable_network_error,
    _USER_AGENT_DO_NAVEGADOR,
    limpar_copias_de_cookies,
)
from logger import ChaquopyLogger
from runtime import _get_yt_dlp_module

# "Sign in to confirm you're not a bot" NAO entra: e o IP marcado, nao o video. Em 24/12/2026 isso
# descartou os 10 videos de um album no aparelho antes da fila; o download tem o caminho rapido
# (innertube.py) e o PO token, que passam desse bloqueio, entao quem decide e o worker.
_MOTIVOS_DEFINITIVOS = (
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
        return {"url": url, "available": motivo is None, "reason": motivo}


# Teto de sondagens simultâneas: o bastante para um álbum caber em ~2 levas, sem
# abrir dezenas de conexões ao YouTube de uma vez numa playlist grande.
_MAX_SONDAGENS_SIMULTANEAS = 8


def _sondar_com_instancia_propria(fabrica, app_files_dir, url):
    with fabrica(app_files_dir) as ydl:
        return _sondar(ydl, url)


def _fabrica_padrao(app_files_dir):
    """Resolve módulo e opções UMA vez (na thread chamadora) e devolve a fábrica por tarefa.

    `_get_yt_dlp_module` mexe em sys.path e num global; chamá-lo de várias threads ao
    mesmo tempo podia carregar o yt-dlp duas vezes.
    """
    modulo = _get_yt_dlp_module(app_files_dir)
    ydl_opts, copia = _opcoes_do_probe(app_files_dir)
    # A cópia de cookies é a mesma para todas as sondagens da chamada (os workers
    # usam o mesmo cookiefile); check_availability a apaga depois que o executor
    # termina, quando nenhuma mais a abre.
    def fabrica(_dir):
        return modulo.YoutubeDL(copy.deepcopy(ydl_opts))

    fabrica.copia_cookies = copia
    return fabrica


def _opcoes_do_probe(app_files_dir):
    ydl_opts = {
        "quiet": True,
        "no_warnings": True,
        # Probe é por URL individual: nunca expandir playlist aqui.
        "noplaylist": True,
        "socket_timeout": 20,
        "retries": 1,
        "http_headers": {"User-Agent": _USER_AGENT_DO_NAVEGADOR},
        # Sem player_client forçado: forçar ["android", "web"] fazia toda busca
        # falhar com "Requested format is not available" (sem PO token).
    }
    copia = _apply_cookies_file(ydl_opts, app_files_dir)
    return ydl_opts, copia


def check_availability(urls_json, app_files_dir=None, _ydl_factory=None):
    """Sonda disponibilidade de cada URL. Retorna JSON (padrao da fachada)."""
    fabrica = None
    try:
        urls = json.loads(urls_json) if isinstance(urls_json, str) else list(urls_json)
    except Exception:
        return json.dumps(_failure_payload("lista de URLs inválida", stage="check_availability_parse"))
    try:
        if not urls:
            return json.dumps({"success": True, "data": {"results": []}})
        fabrica = _ydl_factory or _fabrica_padrao(app_files_dir)
        trabalhadores = min(_MAX_SONDAGENS_SIMULTANEAS, len(urls))
        with ThreadPoolExecutor(max_workers=trabalhadores, thread_name_prefix="probe") as executor:
            # map devolve na ordem da entrada, não na de término; uma exceção de uma
            # tarefa (ex.: fábrica quebrada) sobe aqui e vira o payload de falha abaixo.
            resultados = list(executor.map(lambda url: _sondar_com_instancia_propria(fabrica, app_files_dir, url), urls))
        return json.dumps({"success": True, "data": {"results": resultados}})
    except Exception as e:
        return json.dumps(_failure_payload(str(e), stage="check_availability", retryable=True))
    finally:
        # Depois que o executor terminou (ele espera as threads), nenhuma instância
        # mais abre a cópia; apagar aqui evita deixar cookies em /tmp entre sondagens.
        limpar_copias_de_cookies(getattr(fabrica, "copia_cookies", None))
