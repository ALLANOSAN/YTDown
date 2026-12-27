import os
import tempfile
import shutil
import re
import time
from datetime import datetime
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, urlparse
from urllib.request import Request, urlopen

_MAX_THUMBNAIL_BYTES = 6 * 1024 * 1024
_USER_AGENT_DO_NAVEGADOR = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
)


def _failure_payload(error, stage, retryable=False, **extra):
    """
    Payload de erro padronizado. Devolve dict — quem chama faz o json.dumps()
    final; serializar aqui gerava JSON dentro de string JSON.
    """
    return {"success": False, "error": str(error), "stage": stage, "retryable": retryable, **extra}


_RETRY_TOKENS = (
    "timeout", "timed out", "temporarily unavailable", "temporary failure", "connection reset",
    "connection aborted", "connection refused", "remote end closed", "network is unreachable",
    "name or service not known", "too many requests", "429", "503",
)


def _is_retryable_network_error(error):
    if isinstance(error, HTTPError):
        return error.code in {408, 429} or error.code >= 500
    if isinstance(error, (URLError, TimeoutError)):
        return True
    text = str(error).lower()
    return any(token in text for token in _RETRY_TOKENS)


def _retry_backoff_seconds(attempt_index, base_seconds):
    return max(0.0, float(base_seconds)) * (2 ** max(0, attempt_index - 1))


def _com_novas_tentativas(acao, attempts, backoff_seconds, aviso):
    """Roda `acao` de novo, com backoff exponencial, só enquanto o erro for de rede transitório."""
    total_attempts = max(1, int(attempts))
    for attempt in range(1, total_attempts + 1):
        try:
            return acao()
        except Exception as e:
            if attempt >= total_attempts or not _is_retryable_network_error(e):
                raise
            delay = _retry_backoff_seconds(attempt, backoff_seconds)
            from logger import ChaquopyLogger

            ChaquopyLogger.warning(f"⚠️ {aviso}, tentativa {attempt}/{total_attempts}: {str(e)}")
            if delay > 0:
                time.sleep(delay)


def _download_url_bytes(url, *, timeout, attempts=3, backoff_seconds=0.6, max_bytes=None, label="request"):
    def baixar():
        request = Request(url, headers={"User-Agent": "YTDown/1.0"})
        with urlopen(request, timeout=timeout) as response:
            chunks, total = [], 0
            while chunk := response.read(8192):
                total += len(chunk)
                if max_bytes and total > int(max_bytes):
                    raise Exception(f"Resposta excedeu limite permitido ({max_bytes} bytes)")
                chunks.append(chunk)
            return b"".join(chunks)

    return _com_novas_tentativas(baixar, attempts, backoff_seconds, f"Falha de rede ({label})")


def _extract_info_with_retry(ydl, url, *, download, attempts=2, backoff_seconds=0.6):
    return _com_novas_tentativas(
        lambda: ydl.extract_info(url, download=download),
        attempts, backoff_seconds, "Falha transitória ao extrair info",
    )


def _parse_iso_datetime(value):
    try:
        return datetime.fromisoformat(str(value))
    except Exception:
        return None


def _normalize_text(value):
    return "" if value is None else re.sub(r"\s+", " ", str(value).strip())


def _strip_generated_suffix(value):
    text = _normalize_text(value)
    if not text:
        return ""
    # UUID antes do hex genérico: o genérico casa os 12 hex finais do UUID e
    # deixa o resto do UUID no título, sem o padrão de UUID nunca mais casar.
    text = re.sub(
        r"[_-][0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", "", text, flags=re.IGNORECASE
    )
    text = re.sub(r"[_-][0-9a-f]{6,}$", "", text, flags=re.IGNORECASE)
    return _normalize_text(text.replace("_", " "))


_ROTULOS_DESCONHECIDOS = {
    "", "unknown", "unknown artist", "desconhecido", "artista desconhecido", "sem artista",
    "sem título", "sem titulo", "videoplayback", "n/a",
}


def _is_unknown_label(value):
    return _normalize_text(value).lower() in _ROTULOS_DESCONHECIDOS


def _guess_artist_from_title(title):
    normalized = _strip_generated_suffix(title)
    for separator in (" - ", " – ", " — ", " | ", " by ", " / "):
        if separator in normalized:
            candidate = _normalize_text(normalized.split(separator, 1)[0])
            if len(candidate) >= 2 and not _is_unknown_label(candidate):
                return candidate
    return ""


def _first_resolved_metadata_value(candidates):
    for candidate in candidates:
        normalized = _strip_generated_suffix(candidate)
        if normalized and not _is_unknown_label(normalized):
            return normalized
    return ""


def _conhecido(value):
    return value if value and not _is_unknown_label(value) else ""


def _resolve_metadata(title, artist, album, info):
    resolved_title = _conhecido(_strip_generated_suffix(title or info.get("title") or "Sem título")) or "Sem título"
    artista_do_titulo = _guess_artist_from_title(resolved_title)
    resolved_artist = (
        _first_resolved_metadata_value([
            artist,
            info.get("artist"),
            info.get("uploader"),
            info.get("channel"),
            info.get("creator"),
            info.get("playlist_uploader"),
            info.get("uploader_id"),
            artista_do_titulo,
        ])
        or _conhecido(artista_do_titulo)
        or _conhecido(resolved_title)
        or "YTDown"
    )
    resolved_album = _first_resolved_metadata_value([album, info.get("album"), info.get("playlist_title")]) or "YTDown"
    return resolved_title, resolved_artist, resolved_album


# Mix/rádio gerados pelo YouTube (list=RD...) são infinitos: o link
# compartilhado de um Mix deve baixar só o vídeo clicado, nunca a "playlist".
_PREFIXOS_DE_RADIO = ("RD",)


def _extrair_id_da_playlist(url):
    """Devolve o valor do parâmetro list= da URL, ou None se não houver."""
    if not url:
        return None
    try:
        query = parse_qs(urlparse(url).query)
    except ValueError:
        return None
    return next((valor for valor in query.get("list") or [] if valor), None)


def _is_pure_playlist_url(url):
    """
    True para /playlist?list=X, sem vídeo. Esse formato ignora noplaylist=True e
    o yt-dlp expande as N faixas, que se sobrescreveriam no output_path único.
    """
    return bool(_extrair_id_da_playlist(url)) and not any(parse_qs(urlparse(url).query).get("v") or [])


def _should_expand_playlist(url):
    """
    Link de álbum/playlist (watch?v=X&list=OLAK5uy_... ou PL...) expande para
    todas as faixas; Mix/rádio (list=RD...) não — o YouTube gera entradas sem fim.
    """
    playlist_id = _extrair_id_da_playlist(url)
    return bool(playlist_id) and not playlist_id.upper().startswith(_PREFIXOS_DE_RADIO)


_MENSAGENS_DE_ERRO_DO_FETCH = (
    ("Sign in to confirm", "YouTube bloqueou a requisição (Bot check)"),
    ("Video unavailable", "Vídeo indisponível"),
    ("confirm your age", "Vídeo com restrição de idade"),
)


def _map_fetch_video_info_error_message(error_msg):
    normalized = str(error_msg)
    return next((msg for trecho, msg in _MENSAGENS_DE_ERRO_DO_FETCH if trecho in normalized), normalized)


_PNG = b"\x89PNG\r\n\x1a\n"
_MIME_POR_EXTENSAO = ((".png", "image/png"), (".webp", "image/webp"), (".jpg", "image/jpeg"), (".jpeg", "image/jpeg"))


def _e_webp(data):
    return data.startswith(b"RIFF") and data[8:12] == b"WEBP"


def _guess_image_mime(url, data):
    lowered = (url or "").lower()
    pela_extensao = next((mime for ext, mime in _MIME_POR_EXTENSAO if lowered.endswith(ext)), None)
    if pela_extensao:
        return pela_extensao
    if data.startswith(_PNG):
        return "image/png"
    return "image/webp" if _e_webp(data) else "image/jpeg"


def _looks_like_image(data):
    """
    Confere a assinatura binária. A capa chega como string que pode ser caminho
    do cache ou URL de metadado remoto: sem isso, qualquer arquivo local
    (cookies.txt, banco) ou página de erro HTTP virava "capa" embutida.
    """
    if not data or len(data) < 12:
        return False
    return data.startswith((b"\xff\xd8\xff", _PNG, b"GIF87a", b"GIF89a", b"BM")) or _e_webp(data)  # JPEG, PNG, GIF, BMP


def _read_local_bytes(local_path):
    if not os.path.isfile(local_path):
        from logger import ChaquopyLogger

        ChaquopyLogger.warning(f"⚠️ Arquivo de capa não encontrado: {local_path}")
        return None
    try:
        file_size = os.path.getsize(local_path)
        if file_size > _MAX_THUMBNAIL_BYTES:
            print(f"⚠️ Capa local excede limite ({file_size} bytes > {_MAX_THUMBNAIL_BYTES})")
            return None
        with open(local_path, "rb") as f:
            data = f.read(_MAX_THUMBNAIL_BYTES + 1)
        if len(data) > _MAX_THUMBNAIL_BYTES:
            print("⚠️ Capa local excede limite ao ler bytes")
            return None
        return data or None
    except Exception as e:
        print(f"⚠️ Falha ao ler capa local: {str(e)}")
        return None


def _download_thumbnail_bytes(thumbnail_url):
    if not thumbnail_url:
        return None
    source = str(thumbnail_url).strip()
    try:
        scheme = (urlparse(source).scheme or "").lower()
    except Exception as e:
        print(f"⚠️ Falha ao interpretar origem da capa: {str(e)}")
        return None

    # Caminho absoluto sem esquema = arquivo do cache de capas do app.
    if not scheme and os.path.isabs(source):
        data = _read_local_bytes(source)
        aviso = "⚠️ Arquivo de capa local não é imagem — ignorado"
    # Só http(s) vai para a rede: urllib resolve file://, data: e ftp:// e viraria
    # leitor de arquivo arbitrário se a origem viesse de metadado remoto.
    elif scheme not in ("http", "https"):
        print(f"⚠️ Origem de capa com esquema não suportado: {scheme or '(nenhum)'}")
        return None
    else:
        try:
            data = _download_url_bytes(
                source, timeout=8, attempts=2, backoff_seconds=0.5,
                max_bytes=_MAX_THUMBNAIL_BYTES, label="thumbnail_download",
            )
        except Exception as e:
            print(f"⚠️ Não foi possível baixar thumbnail para APIC: {str(e)}")
            return None
        aviso = "⚠️ Resposta da capa não é imagem — ignorada"

    if not _looks_like_image(data):
        print(aviso)
        return None
    return data


def _normalize_tag_value(value):
    if value is None:
        return ""
    if isinstance(value, (list, tuple)):
        return _normalize_tag_value(value[0]) if value else ""
    if isinstance(value, bytes):
        value = value.decode("utf-8", errors="ignore")
    return str(value).strip().casefold()


def _apply_cookies_file(ydl_opts, app_files_dir):
    """
    Aponta o yt-dlp para uma copia temporaria do cookies.txt da conta logada, se existir: com ele o
    YouTube deixa de esconder vídeos que nega ao acesso anônimo.

    A copia e de uso privado (o yt-dlp regrava o cookiefile ao fechar): quem chama deve apagar
    depois com limpar_copias_de_cookies, nunca reusar o arquivo entre tarefas simultaneas.

    Só aplica se for Netscape válido: arquivo truncado (import quebrado) faz o
    yt-dlp FALHAR TODA a playlist com "does not look like a Netscape format".
    """
    if not app_files_dir:
        return
    cookies_path = os.path.join(app_files_dir, "cookies.txt")
    try:
        with open(cookies_path, "rb") as f:
            head = f.read(1024)
    except OSError:
        return
    # O yt-dlp exige exatamente "# Netscape HTTP Cookie File" como primeira linha.
    if not head.startswith(b"# Netscape HTTP Cookie File"):
        return
    # O yt-dlp regrava o cookiefile ao fechar. Em 24/12/2026 ele gravou por cima do importado a
    # versao sem os cookies de login (5 -> 2) e a conta deixou de valer: ele recebe uma copia
    # propria por chamada. Uma copia por thread nao bastava: as 8 sondagens de check_availability
    # rodavam na mesma thread e compartilhavam o arquivo, e a ultima gravacao truncava o jar
    # que as outras ainda liam (lote inteiro falhando).
    copia = None
    try:
        fd, copia = tempfile.mkstemp(prefix="ytdown_cookies_", suffix=".txt")
        os.close(fd)
        shutil.copyfile(cookies_path, copia)
    except OSError:
        # copyfile falhou com a copia ja criada: apagar, senao o arquivo vaza
        # em /tmp com o jar de cookies da conta.
        if copia:
            try:
                os.unlink(copia)
            except OSError:
                pass
        return None
    ydl_opts["cookiefile"] = copia
    return copia


def limpar_copias_de_cookies(*caminhos):
    """Apaga as cópias temporárias de cookies.txt feitas por _apply_cookies_file.

    A cópia existe só enquanto o yt-dlp a usa: ele regrava o cookiefile ao fechar e
    sobrescreveria o arquivo importado (e com ele os cookies de login). Quem chama
    apaga depois do download/probes, nunca antes — cada thread tem sua própria cópia,
    então downloads em paralelo não apagam a cópia um do outro.
    """
    for caminho in caminhos:
        if not caminho:
            continue
        try:
            os.unlink(caminho)
        except OSError:
            pass
