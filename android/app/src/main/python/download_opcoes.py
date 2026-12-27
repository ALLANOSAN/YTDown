"""Opções do yt-dlp: binários FFmpeg, formatos de áudio/vídeo, motor de JS e cache.

Separado de download.py para deixar a montagem das opções coesa; download.py reexporta
tudo que existia no módulo antigo para manter a API e os pontos de patch.
"""
import os

import motor_js
from logger import ChaquopyLogger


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


# Áudio que o YouTube já entrega pronto em cada formato. "bestaudio" escolhe o Opus
# (251) mesmo com o M4A (140) disponível, e o ffmpeg reconvertia a música inteira
# (medido: ~4,5 s por faixa de 3:23, contra ~0,2 s só copiando). Sem ela, o melhor áudio.
_FORMATO_PRONTO = {
    "m4a": "bestaudio[ext=m4a]",
    "aac": "bestaudio[ext=m4a]",
    "opus": "bestaudio[acodec=opus]",
}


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
            "outtmpl": output_path,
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


def _build_video_download_options(ydl_opts, selected_format, quality, has_ffmpeg, output_path):
    desired_container = selected_format if selected_format in {"mp4", "mkv", "webm"} else "mp4"
    height = str(quality).replace("p", "")
    if not height.isdigit():
        height = "1080"
    ChaquopyLogger.debug(f"Configurando Vídeo: Altura={height}, Container={desired_container}", category="DOWNLOAD")

    if has_ffmpeg:
        ydl_opts.update({
            "format": f"bestvideo[height<={height}]+bestaudio/best[height<={height}]",
            "merge_output_format": desired_container,
        })
    else:
        ydl_opts["format"] = f"best[height<={height}][ext={desired_container}]/best[height<={height}]"
    # O vídeo não tem conversão: o outtmpl já vem no ydl_opts e o output_path
    # tem que voltar para o caller (antes devolvia None e ele gravava None).
    return ydl_opts, output_path


def _build_download_options(ydl_opts, format_type, selected_format, quality, has_ffmpeg, output_path):
    if format_type == "audio":
        return _build_audio_download_options(ydl_opts, selected_format, quality, has_ffmpeg, output_path)
    return _build_video_download_options(ydl_opts, selected_format, quality, has_ffmpeg, output_path)


def _pasta_de_cache(ydl_opts, app_files_dir):
    """Cache do yt-dlp na pasta do app. No aparelho HOME e "/", e o padrao (~/.cache/yt-dlp) nao
    pode ser gravado: o yt-dlp desistia calado e o QuickJS resolvia o desafio do YouTube do zero
    em toda musica (~17,5 s cada, medido em 24/12/2026). Com cache, so a primeira de cada versao
    do player do YouTube paga esse tempo."""
    if app_files_dir:
        ydl_opts["cachedir"] = os.path.join(app_files_dir, "cache_do_yt_dlp")


def _motor_de_js(ydl_opts, native_lib_dir):
    """Usa o QuickJS embutido (jniLibs/arm64-v8a/libqjs_exe.so, quickjs-ng 0.18.0 compilado com o
    NDK) como motor de JavaScript do yt-dlp. O aparelho nao tem deno/node: sem motor, o cliente tv
    que o yt-dlp usa com a conta logada (cookies) devolve o endereco cifrado e o download terminava
    em "Requested format is not available" (24/12/2026). Os scripts que resolvem o desafio vem do
    pacote yt-dlp-ejs; `ejs:github` deixa o yt-dlp busca-los se a versao do pacote nao servir mais
    (yt-dlp atualizado em runtime).

    Antes do QuickJS vem a WebView do app (motor_js.py, V8 com JIT): o extractor_args liga o
    provedor dela neste YoutubeDL; sem a ponte do Kotlin ele fica indisponivel e o QuickJS segue
    como reserva, que tambem assume se a WebView falhar ou estourar o tempo."""
    for chave, valor in motor_js.argumentos_do_extrator().items():
        ydl_opts.setdefault("extractor_args", {}).setdefault(chave, {}).update(valor)
    ydl_opts["remote_components"] = {"ejs:github"}
    caminho = os.path.join(native_lib_dir, "libqjs_exe.so") if native_lib_dir else None
    if caminho and os.path.isfile(caminho):
        ydl_opts["js_runtimes"] = {"quickjs": {"path": caminho}}


def _clientes_de_navegador(ydl_opts, credencial, ligado):
    """Soma o cliente mweb aos padrao do yt-dlp quando ha credencial WebPO e [ligado].

    Com motor de JS, o padrao anonimo do yt-dlp 2026.12.12 e ('tv_samsung', 'visionos'): nenhum
    dos dois pede PO token, entao a credencial (token WEB do BotGuard) nao ia para ninguem. O mweb
    pede o token GVS e e o recomendado pelo guia de PO token do yt-dlp. "default" continua na
    lista: quem escolhe os clientes de sempre ainda e o yt-dlp (ver CLAUDE.md, player_client).
    Sem token GVS (so integridade Android) o mweb nao teria token: fica de fora. Desligado por
    padrao ate o aparelho provar que ajuda (MotorJsNoAparelhoTest)."""
    if not (credencial and ligado and credencial.get("po_token_gvs")):
        return
    youtube = ydl_opts.setdefault("extractor_args", {}).setdefault("youtube", {})
    youtube["player_client"] = ["default", "mweb"]


def _ffmpeg_options(ydl_opts, native_lib_dir, app_files_dir, ffmpeg_bin):
    ydl_opts["ffmpeg_location"] = ffmpeg_bin
    ffprobe_bin = _resolve_ffmpeg_binary(native_lib_dir, app_files_dir, "ffprobe")
    if ffprobe_bin and os.path.exists(ffprobe_bin) and os.path.getsize(ffprobe_bin) == os.path.getsize(ffmpeg_bin):
        ChaquopyLogger.error("⚠️ FFprobe placeholder detectado. Ignorando.", category="STORAGE")
        ffprobe_bin = None
    ydl_opts["ffprobe_location"] = ffprobe_bin
    ChaquopyLogger.debug(f"🚀 FFmpeg ativo: {ffmpeg_bin}", category="STORAGE")
