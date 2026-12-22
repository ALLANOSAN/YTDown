import json
import os
import time
from logger import ChaquopyLogger, log_failure
from runtime import _get_yt_dlp_module
from helpers import (
    _apply_cookies_file,
    _is_pure_playlist_url,
    _is_retryable_network_error,
    _resolve_metadata,
)
from metadata import _force_metadata_with_mutagen


def _prepare_ffmpeg_runtime(native_lib_dir, app_files_dir):
    ChaquopyLogger.debug(f"Preparando runtime FFmpeg. Libs: {native_lib_dir}", category="FLOW")

    def _clean_path_append(env_name, new_path):
        parts = [p for p in os.environ.get(env_name, "").split(":") if p]
        if new_path in parts:
            return False
        os.environ[env_name] = ":".join([new_path] + parts)
        return True

    for diretorio, rotulo in ((native_lib_dir, "libs"), (app_files_dir, "files")):
        if diretorio and os.path.isdir(diretorio):
            _clean_path_append("LD_LIBRARY_PATH", diretorio)
            if _clean_path_append("PATH", diretorio):
                ChaquopyLogger.debug(f"🚀 PATH atualizado ({rotulo}): {diretorio}")


def _resolve_ffmpeg_binary(native_lib_dir, app_files_dir, binary_name="ffmpeg"):
    """
    No Android 10+ só executa binário que estiver no diretório de libs nativas,
    com prefixo 'lib' e extensão '.so'. A pasta de arquivos é só reserva.
    """
    ChaquopyLogger.debug(f"Buscando binário: {binary_name}", category="STORAGE")
    if native_lib_dir:
        for name in (f"lib{binary_name}_exe.so", f"lib{binary_name}.so"):
            path = os.path.join(native_lib_dir, name)
            if os.path.exists(path):
                ChaquopyLogger.debug(f"🎯 Binário nativo encontrado: {path}", category="STORAGE")
                return path

    if app_files_dir:
        path = os.path.join(app_files_dir, binary_name)
        if os.path.exists(path) and os.access(path, os.X_OK):
            ChaquopyLogger.debug(f"⚠️ Binário encontrado em app_files (fallback): {path}", category="STORAGE")
            return path

    ChaquopyLogger.error(f"❌ Binário {binary_name} não encontrado!", category="STORAGE")
    return None


def _resolve_audio_codec(selected_format, quality):
    if selected_format in {"mp3", "m4a", "aac", "flac", "wav", "opus", "ogg"}:
        return selected_format
    return "mp3" if str(quality) == "320" else "m4a"


def _resolve_preferred_audio_quality(quality, desired_codec):
    if desired_codec in {"wav", "flac"}:
        return "0"
    quality_str = str(quality)
    return quality_str if quality_str.isdigit() else "192"


def _resolve_video_container(selected_format):
    return selected_format if selected_format in {"mp4", "mkv", "webm"} else "mp4"


def _resolve_video_height(quality):
    height = str(quality).replace("p", "")
    return height if height.isdigit() else "1080"


# Áudio que o YouTube já entrega pronto em cada formato. "bestaudio" escolhe o Opus
# (251) mesmo com o M4A (140) disponível, e o ffmpeg reconvertia a música inteira
# (medido: ~4,5 s por faixa de 3:23, contra ~0,2 s só copiando). Sem ela, o melhor áudio.
_FORMATO_PRONTO = {
    "m4a": "bestaudio[ext=m4a]",
    "aac": "bestaudio[ext=m4a]",
    "opus": "bestaudio[acodec=opus]",
}

_TENTATIVAS_DE_DOWNLOAD = 3


def _formato_de_audio(desired_codec):
    pronto = _FORMATO_PRONTO.get(desired_codec)
    return f"{pronto}/bestaudio/best" if pronto else "bestaudio/best"


def _build_audio_download_options(ydl_opts, selected_format, quality, has_ffmpeg, output_path):
    desired_codec = _resolve_audio_codec(selected_format, quality)
    preferred_quality = _resolve_preferred_audio_quality(quality, desired_codec)
    ChaquopyLogger.debug(f"Configurando Áudio: Codec={desired_codec}, Qualidade={preferred_quality}", category="DOWNLOAD")

    if has_ffmpeg:
        ydl_opts.update({
            "format": _formato_de_audio(desired_codec),
            "postprocessors": [{
                "key": "FFmpegExtractAudio",
                "preferredcodec": desired_codec,
                "preferredquality": preferred_quality,
            }],
        })
        return ydl_opts, output_path

    # Sem FFmpeg não há conversão: formatos que exigem converter caem para m4a.
    fallback_ext = "m4a" if desired_codec == "aac" else desired_codec
    if fallback_ext in {"mp3", "wav", "flac", "ogg"}:
        ChaquopyLogger.error(f"⚠️ FFmpeg ausente! Forçando fallback de {fallback_ext} para m4a", category="STORAGE")
        if output_path.lower().endswith(f".{fallback_ext}"):
            output_path = output_path[: -(len(fallback_ext) + 1)] + ".m4a"
        fallback_ext = "m4a"

    ydl_opts.update({"format": f"bestaudio[ext={fallback_ext}]/bestaudio/best", "outtmpl": output_path})
    return ydl_opts, output_path


def _build_video_download_options(ydl_opts, selected_format, quality, has_ffmpeg):
    desired_container = _resolve_video_container(selected_format)
    height = _resolve_video_height(quality)
    ChaquopyLogger.debug(f"Configurando Vídeo: Altura={height}, Container={desired_container}", category="DOWNLOAD")

    if has_ffmpeg:
        ydl_opts.update({
            "format": f"bestvideo[height<={height}]+bestaudio/best[height<={height}]",
            "merge_output_format": desired_container,
        })
    else:
        ydl_opts["format"] = f"best[height<={height}][ext={desired_container}]/best[height<={height}]"
    return ydl_opts, None


def _build_download_options(ydl_opts, format_type, selected_format, quality, has_ffmpeg, output_path):
    if format_type == "audio":
        return _build_audio_download_options(ydl_opts, selected_format, quality, has_ffmpeg, output_path)
    return _build_video_download_options(ydl_opts, selected_format, quality, has_ffmpeg)


def _resolve_downloaded_files(ydl, entries, format_type):
    # Par (filepath, info): fica alinhado com a entry válida mesmo quando entries
    # contém None (vídeos indisponíveis).
    files = []
    for entry in entries or []:
        if not entry:
            continue
        filepath = _find_downloaded_file(ydl.prepare_filename(entry), format_type)
        if filepath and os.path.exists(filepath):
            files.append((filepath, entry))
    return files


def _apply_tags_to_files(files_with_info, artist, album, artwork_url):
    if not files_with_info:
        return False
    success = True
    for filepath, info in files_with_info:
        title = info.get("title", os.path.splitext(os.path.basename(filepath))[0])
        injected = _force_metadata_with_mutagen(
            filepath, *_resolve_metadata(title, artist, album, info), artwork_url or info.get("thumbnail")
        )
        if injected:
            ChaquopyLogger.debug(f"✅ Tags injetadas em {filepath}", category="FLOW")
        else:
            ChaquopyLogger.error(f"⚠️ Falha ao injetar tags em {filepath}", category="FLOW")
            success = False
    return success


def _ffmpeg_options(ydl_opts, native_lib_dir, app_files_dir, ffmpeg_bin):
    ydl_opts["ffmpeg_location"] = ffmpeg_bin
    ffprobe_bin = _resolve_ffmpeg_binary(native_lib_dir, app_files_dir, "ffprobe")
    if ffprobe_bin and os.path.exists(ffprobe_bin) and os.path.getsize(ffprobe_bin) == os.path.getsize(ffmpeg_bin):
        ChaquopyLogger.error("⚠️ FFprobe placeholder detectado. Ignorando.", category="STORAGE")
        ffprobe_bin = None
    ydl_opts["ffprobe_location"] = ffprobe_bin
    ChaquopyLogger.debug(f"🚀 FFmpeg ativo: {ffmpeg_bin}", category="STORAGE")


def download_video(
    url,
    output_path,
    format_type="best",
    quality="best",
    native_lib_dir=None,
    app_files_dir=None,
    artist=None,
    album=None,
    title=None,
    artwork_url=None,
    selected_format=None,
    progress_callback=None,
):
    ChaquopyLogger.info(f"Iniciando download_video: {url}", category="FLOW")

    # /playlist?list=X ignora noplaylist=True e as N faixas cairiam no mesmo
    # output_path. Recusa antes de baixar: o fetch_video_info expande a fila.
    if _is_pure_playlist_url(url):
        return json.dumps(log_failure(
            "URL de playlist não pode virar um único arquivo — "
            "enfileire uma faixa por vez",
            stage="playlist_url_rejeitada",
        ))

    progress_data = {"percent": 0}

    def progress_hook(d):
        if d["status"] == "downloading":
            # A chave vem com None quando o servidor não manda tamanho; `None > 0`
            # levantava TypeError no hook e o yt-dlp abortava o download inteiro.
            total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
            downloaded = d.get("downloaded_bytes") or 0
            if total > 0:
                progress_data["percent"] = int((downloaded / total) * 100)
            elif d.get("_percent_str"):
                try:
                    progress_data["percent"] = int(float(d["_percent_str"].replace("%", "").strip()))
                except Exception:
                    pass
            speed = d.get("_speed_str", "N/A")
            eta = d.get("_eta_str", "N/A")
            ChaquopyLogger.download(f"⬇️ {progress_data['percent']}% | Velocidade: {speed} | ETA: {eta}")

        if d["status"] == "finished":
            progress_data["percent"] = 100
            ChaquopyLogger.info("✅ Download de arquivo concluído pelo yt-dlp", category="FLOW")

        if progress_callback is not None:
            try:
                progress_callback.onProgress(progress_data["percent"])
            except Exception:
                pass

    ffmpeg_bin = _resolve_ffmpeg_binary(native_lib_dir, app_files_dir, "ffmpeg")
    has_ffmpeg = bool(ffmpeg_bin and os.path.exists(ffmpeg_bin))
    if has_ffmpeg:
        _prepare_ffmpeg_runtime(native_lib_dir, app_files_dir)

    ydl_opts = {
        "outtmpl": output_path,
        "progress_hooks": [progress_hook],
        "quiet": True,
        "no_warnings": False,
        "socket_timeout": 60,
        "retries": 5,
        "fragment_retries": 10,
        "logger": ChaquopyLogger,
        # Cada chamada baixa UM vídeo para UM output_path fixo, sem placeholder por
        # faixa: reexpandir a playlist aqui fazia as N faixas se sobrescreverem no
        # mesmo arquivo. A expansão é no fetch_video_info (um item de fila por faixa).
        "noplaylist": True,
        # Vídeo indisponível (semi-privado/bot-check) não aborta a playlist: pula a entry.
        "ignoreerrors": True,
    }

    # cookies.txt da conta logada (se importado) desbloqueia vídeos escondidos do anônimo.
    _apply_cookies_file(ydl_opts, app_files_dir)

    if app_files_dir:
        candidatos = (os.path.join(app_files_dir, "cacert.pem"), os.path.join(app_files_dir, "python", "cacert.pem"))
        cacert_path = next((p for p in candidatos if os.path.isfile(p)), None)
        if cacert_path:
            ydl_opts["ca_cert"] = cacert_path
            ChaquopyLogger.network(f"🔐 CA bundle configurado: {cacert_path}")

    if has_ffmpeg:
        _ffmpeg_options(ydl_opts, native_lib_dir, app_files_dir, ffmpeg_bin)

    ydl_opts, output_path = _build_download_options(
        ydl_opts, format_type, (selected_format or "").strip().lower(), quality, has_ffmpeg, output_path
    )

    try:
        ChaquopyLogger.info("Preparando módulo yt-dlp...", category="FLOW")
        with _get_yt_dlp_module(app_files_dir).YoutubeDL(ydl_opts) as ydl:
            ChaquopyLogger.info("Extraindo informações e iniciando download...", category="FLOW")
            # O YouTube às vezes recusa o áudio (HTTP 403) e aceita em seguida. Com
            # ignoreerrors o yt-dlp devolve o vídeo sem gravar o arquivo; pedir de
            # novo gera outro endereço. Vídeo indisponível volta None e não repete.
            for tentativa in range(1, _TENTATIVAS_DE_DOWNLOAD + 1):
                downloaded_info = ydl.extract_info(url, download=True)
                if not downloaded_info or downloaded_info.get("_type") == "playlist":
                    break
                final_filename = _find_downloaded_file(ydl.prepare_filename(downloaded_info), format_type)
                if final_filename and os.path.exists(final_filename):
                    break
                if tentativa < _TENTATIVAS_DE_DOWNLOAD:
                    ChaquopyLogger.info(
                        f"Arquivo nao veio (YouTube recusou?); tentativa {tentativa + 1} de {_TENTATIVAS_DE_DOWNLOAD}",
                        category="FLOW",
                    )
                    time.sleep(tentativa)

            # Com ignoreerrors=True, vídeo único que falha volta None em vez de lançar.
            if not downloaded_info:
                return json.dumps(log_failure(
                    "Falha ao obter informações do vídeo (possivelmente indisponível sem login)",
                    stage="extract_info",
                ))

            if downloaded_info.get("_type") == "playlist":
                return _resultado_da_playlist(ydl, downloaded_info, format_type, artist, album, artwork_url)

            if not final_filename or not os.path.exists(final_filename):
                return json.dumps(log_failure(f"Arquivo não encontrado: {final_filename}", stage="final_file_validation"))

            ChaquopyLogger.info(f"📁 Arquivo final localizado: {final_filename}", category="STORAGE")

            # Valores de reserva: se _resolve_metadata levantar, o retorno ainda
            # precisa deles (antes era NameError e o download já feito virava falha).
            resolved_title = (title or "").strip() or downloaded_info.get("title")
            resolved_artist, resolved_album = artist, album
            tags_injected = False
            try:
                ChaquopyLogger.info("🎨 Iniciando injeção de metadados e capa...", category="FLOW")
                # Título editado no app tem prioridade; vazio cai no do YouTube.
                resolved_title, resolved_artist, resolved_album = _resolve_metadata(
                    (title or "").strip() or downloaded_info.get("title", "Sem título"),
                    artist,
                    album,
                    downloaded_info,
                )
                ChaquopyLogger.debug(f"📝 Aplicando: {resolved_title} | Artista: {resolved_artist}", category="FLOW")
                tags_injected = _force_metadata_with_mutagen(
                    final_filename, resolved_title, resolved_artist, resolved_album,
                    artwork_url or downloaded_info.get("thumbnail"),
                )
                if tags_injected:
                    ChaquopyLogger.info("✅ Metadados injetados com sucesso.", category="FLOW")
                else:
                    ChaquopyLogger.error("⚠️ Mutagen falhou ao injetar metadados.", category="FLOW")
            except Exception as e:
                ChaquopyLogger.error(f"⚠️ Erro ao processar metadados: {str(e)}", category="FLOW")

            return json.dumps({
                "success": True,
                "message": "Download completed",
                "progress": 100,
                "filename": final_filename,
                "tags_injected": tags_injected,
                "detected_title": resolved_title,
                "detected_artist": resolved_artist,
                "detected_album": resolved_album,
            })

    except Exception as e:
        return json.dumps(log_failure(e, stage="yt_dlp_execution", retryable=_is_retryable_network_error(e)))


def _resultado_da_playlist(ydl, downloaded_info, format_type, artist, album, artwork_url):
    ChaquopyLogger.info("Detectado modo Playlist.", category="FLOW")
    downloaded_files = _resolve_downloaded_files(ydl, downloaded_info.get("entries", []), format_type)
    if not downloaded_files:
        return json.dumps(log_failure("Playlist vazia ou falha no download dos itens", stage="playlist_validation"))
    tags_injected = _apply_tags_to_files(
        downloaded_files, artist, album, artwork_url or downloaded_info.get("thumbnail")
    )
    return json.dumps({
        "success": True,
        "message": "Playlist download completed",
        "progress": 100,
        "filename": downloaded_files[0][0],
        "filenames": [f for f, _ in downloaded_files],
        "tags_injected": tags_injected,
        "detected_title": downloaded_info.get("title", "Playlist"),
    })


def _find_downloaded_file(orig_filename, format_type):
    if os.path.exists(orig_filename):
        return orig_filename

    base_name = os.path.splitext(orig_filename)[0]
    dir_name = os.path.dirname(orig_filename)
    if format_type == "audio":
        extensions = [".m4a", ".webm", ".mp3", ".flac", ".wav", ".aac", ".ogg", ".opus"]
    else:
        extensions = [".mp4", ".mkv", ".webm", ".avi"]

    for ext in extensions:
        if os.path.exists(base_name + ext):
            return base_name + ext

    if os.path.exists(dir_name):
        # Sobras do yt-dlp (.part, .ytdl, .temp, fragmentos) começam com o mesmo
        # nome e eram devolvidas como "o arquivo baixado".
        prefixo = os.path.basename(base_name)
        sobras = (".part", ".ytdl", ".temp", ".tmp")
        for f in os.listdir(dir_name):
            if not f.startswith(prefixo):
                continue
            if f.endswith(sobras) or ".part-Frag" in f or ".f" in os.path.splitext(f)[0][len(prefixo):]:
                continue
            return os.path.join(dir_name, f)

    return orig_filename
