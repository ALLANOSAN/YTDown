import json

from runtime import _get_yt_dlp_module
from helpers import (
    _apply_cookies_file,
    _extract_info_with_retry,
    _failure_payload,
    _is_retryable_network_error,
    _map_fetch_video_info_error_message,
    _should_expand_playlist,
)

# Chave no JSON -> chave do formato no yt-dlp.
_CAMPOS_DE_FORMATO = {
    "format_id": "format_id",
    "ext": "ext",
    "height": "height",
    "note": "format_note",
    "vcodec": "vcodec",
    "acodec": "acodec",
    "filesize": "filesize",
    "tbr": "tbr",
}


def _resumo(info, url):
    """Campos que o Kotlin lê de cada item (e do topo da resposta)."""
    return {
        "id": info.get("id", ""),
        "title": info.get("title") or info.get("display_id") or "Sem título",
        "thumbnail": info.get("thumbnail", ""),
        "duration": info.get("duration", 0),
        "url": url,
        "artist": info.get("artist") or "",
        "uploader": info.get("uploader") or info.get("channel") or "",
        "album": info.get("album") or "",
    }


def fetch_video_info(url, app_files_dir=None):
    ydl_opts = {
        "format": "bestaudio/best",
        "quiet": True,
        "no_warnings": True,
        # "in_playlist" e não True: achata só os itens DE DENTRO da playlist (evita
        # timeout) e ainda resolve o vídeo pedido. Com True vinha {_type: "url",
        # title: None} e o álbum inteiro virava um único item "Sem título".
        "extract_flat": "in_playlist",
        # Link de álbum expande para todas as faixas; Mix/rádio (list=RD...) não.
        "noplaylist": not _should_expand_playlist(url),
        "socket_timeout": 20,
        "retries": 2,
        "fragment_retries": 3,
        "http_headers": {
            "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        },
        # Sem player_client forçado: forçar ["android", "web"] fazia toda busca
        # falhar com "Requested format is not available" (sem PO token).
    }
    # cookies.txt da conta logada (se importado) desbloqueia vídeos escondidos do anônimo.
    _apply_cookies_file(ydl_opts, app_files_dir)

    try:
        with _get_yt_dlp_module(app_files_dir).YoutubeDL(ydl_opts) as ydl:
            info = _extract_info_with_retry(ydl, url, download=False, attempts=2, backoff_seconds=1.0)
            if info is None:
                return json.dumps({"success": False, "error": "Não foi possível obter informações do vídeo"})

            is_playlist = info.get("_type", "video") == "playlist"
            if is_playlist:
                entries = [
                    _resumo(entry, entry.get("webpage_url") or entry.get("url")
                            or f"https://www.youtube.com/watch?v={entry.get('id')}")
                    for entry in info.get("entries", []) or []
                    if entry
                ]
                formats = []
            else:
                entries = [_resumo(info, url)]
                formats = [
                    {chave: f.get(origem) for chave, origem in _CAMPOS_DE_FORMATO.items()}
                    for f in info.get("formats", [])
                ]

            return json.dumps({
                "success": True,
                "data": {**_resumo(info, url), "is_playlist": is_playlist, "entries": entries, "formats": formats},
            })
    except Exception as e:
        return json.dumps(_failure_payload(
            _map_fetch_video_info_error_message(str(e)),
            stage="fetch_video_info",
            retryable=_is_retryable_network_error(e),
        ))
