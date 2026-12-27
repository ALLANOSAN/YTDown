"""Download de áudio/vídeo pelo yt-dlp.

Este módulo guarda o fluxo principal (download_video, playlist, validação do arquivo final e
tags) e reexporta as funções dos módulos separados — download_opcoes (opções/binários),
download_em_partes (Range, extração e FixupM4a) e download_caminho_rapido (pedido direto ao
player). Assim tudo continua acessível como atributo de `download`.
"""
import json
import os
import time

import innertube
import motor_js
from logger import ChaquopyLogger, log_failure
from runtime import _get_yt_dlp_module
from helpers import (
    _apply_cookies_file,
    _is_pure_playlist_url,
    _is_retryable_network_error,
    _resolve_metadata,
    limpar_copias_de_cookies,
)
from metadata import _force_metadata_with_mutagen

from download_opcoes import (
    _FORMATO_PRONTO,
    _build_audio_download_options,
    _build_download_options,
    _build_video_download_options,
    _clientes_de_navegador,
    _ffmpeg_options,
    _formato_de_audio,
    _motor_de_js,
    _pasta_de_cache,
    _prepare_ffmpeg_runtime,
    _resolve_audio_codec,
    _resolve_ffmpeg_binary,
    _resolve_preferred_audio_quality,
)
from download_em_partes import (
    _MINIMO_PARA_DIVIDIR,
    _PARTES_POR_ARQUIVO,
    _TETO_POR_PEDIDO,
    _alvo_em_partes,
    _baixar_em_partes,
    _corrigir_m4a_dash,
    _disponivel_em,
    _esperar_o_anuncio,
    _extrair_e_baixar,
    _faixas,
    _pos_processador_m4a,
)
from download_caminho_rapido import (
    _baixar_pelo_caminho_rapido,
    _prazo_do_anuncio,
)

_TENTATIVAS_DE_DOWNLOAD = 3


def _registrar_bot_check(diagnostico, motivo):
    """Marca no diagnostico do download que algum cliente/yt-dlp recusou por bot-check."""
    diagnostico["bot_check"] = True
    if not diagnostico.get("bot_check_motivo"):
        diagnostico["bot_check_motivo"] = motivo


class _LoggerDoDiagnostico:
    """Repassa o log do yt-dlp ao ChaquopyLogger e anota bot-check para a tela de diagnostico.

    O yt-dlp devolve o erro de bot-check pela logger (com ignoreerrors=True, report_error chama
    logger.error). Guardar so a frase localizada evita persistir URLs e o resto da linha.
    """

    def __init__(self, diagnostico):
        self._diagnostico = diagnostico

    def _anotar(self, message):
        frase = innertube.frase_de_bot_check(message)
        if frase:
            _registrar_bot_check(self._diagnostico, f"yt-dlp: {frase}")

    def debug(self, message, *args, **kwargs):
        ChaquopyLogger.debug(message, *args, **kwargs)

    def info(self, message, *args, **kwargs):
        ChaquopyLogger.info(message, *args, **kwargs)

    def warning(self, message, *args, **kwargs):
        self._anotar(message)
        ChaquopyLogger.warning(message, *args, **kwargs)

    def error(self, message, *args, **kwargs):
        self._anotar(message)
        ChaquopyLogger.error(message, *args, **kwargs)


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
    partes=_PARTES_POR_ARQUIVO,
    credencial_json=None,
    clientes_de_navegador=False,
):
    """[credencial_json]: {"visitor_data", "po_token_gvs", "po_token_player", "po_token_android"}
    gerado pelo Kotlin (BotGuard na WebView + integridade Android), ou None. Audio tenta primeiro
    o caminho rapido (innertube.py), com ou sem ela; com ela, a volta ao yt-dlp leva os tokens
    pelo extractor_args. [clientes_de_navegador] soma o mweb (que usa o token WebPO) aos clientes
    padrao; desligado por padrao."""
    ChaquopyLogger.info(f"Iniciando download_video: {url}", category="FLOW")
    credencial = innertube.ler_credencial(credencial_json)
    innertube.limpar_diagnostico()
    # Diagnostico devolvido no JSON e persistido pelo Kotlin: caminho usado, cliente do
    # caminho rapido e se houve recusa por bot-check. Nunca leva token nem URL assinada.
    diagnostico = {
        "caminho": None,
        "cliente": None,
        "bot_check": False,
        "bot_check_motivo": None,
    }

    def com_diagnostico(payload):
        return {**payload, **diagnostico}

    # /playlist?list=X ignora noplaylist=True e as N faixas cairiam no mesmo
    # output_path. Recusa antes de baixar: o fetch_video_info expande a fila.
    if _is_pure_playlist_url(url):
        return json.dumps(com_diagnostico(log_failure(
            "URL de playlist não pode virar um único arquivo — "
            "enfileire uma faixa por vez",
            stage="playlist_url_rejeitada",
        )))
    diagnostico["caminho"] = "yt_dlp"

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
            ChaquopyLogger.debug(
                f"⬇️ {progress_data['percent']}% | Velocidade: {d.get('_speed_str', 'N/A')} | ETA: {d.get('_eta_str', 'N/A')}"
            )

        if d["status"] == "finished":
            progress_data["percent"] = 100
            ChaquopyLogger.info("✅ Download de arquivo concluído pelo yt-dlp", category="FLOW")

        if progress_callback is not None:
            try:
                progress_callback.onProgress(progress_data["percent"])
            except Exception:
                pass

    def avisar_progresso(pct):
        progress_hook({"status": "downloading", "downloaded_bytes": pct, "total_bytes": 100})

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
        "logger": _LoggerDoDiagnostico(diagnostico),
        # Cada chamada baixa UM vídeo para UM output_path fixo, sem placeholder por
        # faixa: reexpandir a playlist aqui fazia as N faixas se sobrescreverem no
        # mesmo arquivo. A expansão é no fetch_video_info (um item de fila por faixa).
        "noplaylist": True,
        # Vídeo indisponível (semi-privado/bot-check) não aborta a playlist: pula a entry.
        "ignoreerrors": True,
    }

    if app_files_dir:
        candidatos = (os.path.join(app_files_dir, "cacert.pem"), os.path.join(app_files_dir, "python", "cacert.pem"))
        cacert_path = next((p for p in candidatos if os.path.isfile(p)), None)
        if cacert_path:
            ydl_opts["ca_cert"] = cacert_path
            ChaquopyLogger.debug(f"🔐 CA bundle configurado: {cacert_path}", category="NETWORK")

    if has_ffmpeg:
        _ffmpeg_options(ydl_opts, native_lib_dir, app_files_dir, ffmpeg_bin)
    _motor_de_js(ydl_opts, native_lib_dir)
    _pasta_de_cache(ydl_opts, app_files_dir)

    ydl_opts, output_path = _build_download_options(
        ydl_opts, format_type, (selected_format or "").strip().lower(), quality, has_ffmpeg, output_path
    )

    copia_cookies = None
    try:
        # cookies.txt da conta logada (se importado) desbloqueia vídeos escondidos do anônimo.
        # A cópia é apagada no finally: o yt-dlp regrava o cookiefile ao fechar e a cópia
        # em /tmp não pode vazar (nem sobrescrever o arquivo importado).
        copia_cookies = _apply_cookies_file(ydl_opts, app_files_dir)
        ChaquopyLogger.info("Preparando módulo yt-dlp...", category="FLOW")
        modulo = _get_yt_dlp_module(app_files_dir)
        motor_js.registrar(modulo)
        # Caminho rapido so para audio com ffmpeg (o FixupM4a e a extracao precisam dele), com
        # ou sem credencial: ios_producer da o 140 sem token, e qualquer recusa (sem URL, login,
        # anuncio sem prazo, Range negado) cai no yt-dlp abaixo.
        # Com cookies.txt importado tambem: o pedido direto e anonimo (nao usa os cookies), mas
        # video que so abre logado vem LOGIN_REQUIRED/UNPLAYABLE e cai no yt-dlp, que usa o
        # cookiefile; o que abre anonimo da o mesmo 140/251 que a conta daria. Custo do erro:
        # um POST de ~0,2 s.
        rapido = format_type == "audio" and has_ffmpeg
        if credencial:
            argumentos = innertube.argumentos_do_extrator(credencial, innertube.clientes_do_yt_dlp(modulo))
            for chave, valor in argumentos.items():
                ydl_opts.setdefault("extractor_args", {}).setdefault(chave, {}).update(valor)
        _clientes_de_navegador(ydl_opts, credencial, clientes_de_navegador)
        with modulo.YoutubeDL(ydl_opts) as ydl:
            ChaquopyLogger.info("Extraindo informações e iniciando download...", category="FLOW")
            # O YouTube às vezes recusa o áudio (HTTP 403) e aceita em seguida. Com
            # ignoreerrors o yt-dlp devolve o vídeo sem gravar o arquivo; pedir de
            # novo gera outro endereço. Vídeo indisponível volta None e não repete.
            for tentativa in range(1, _TENTATIVAS_DE_DOWNLOAD + 1):
                downloaded_info = None
                origem = "yt_dlp"
                if rapido and tentativa == 1:
                    downloaded_info = _baixar_pelo_caminho_rapido(
                        ydl, modulo, url, credencial, _resolve_audio_codec((selected_format or "").strip().lower(), quality),
                        partes, avisar_progresso, ydl_opts.get("ca_cert"))
                    diag_rapido = innertube.diagnostico_do_caminho_rapido()
                    if diag_rapido.get("cliente"):
                        diagnostico["cliente"] = diag_rapido["cliente"]
                    if diag_rapido.get("bot_check"):
                        _registrar_bot_check(diagnostico, diag_rapido.get("bot_check_motivo") or "bot check")
                    if downloaded_info:
                        origem = "caminho_rapido"
                if not downloaded_info:
                    downloaded_info = _extrair_e_baixar(ydl, url, partes, avisar_progresso, ydl_opts.get("ca_cert"))
                    origem = "yt_dlp"
                diagnostico["caminho"] = origem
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
                return json.dumps(com_diagnostico(log_failure(
                    "Falha ao obter informações do vídeo (possivelmente indisponível sem login)",
                    stage="extract_info",
                )))

            if downloaded_info.get("_type") == "playlist":
                return _resultado_da_playlist(ydl, downloaded_info, format_type, artist, album, artwork_url, diagnostico)

            if not final_filename or not os.path.exists(final_filename):
                return json.dumps(com_diagnostico(
                    log_failure(f"Arquivo não encontrado: {final_filename}", stage="final_file_validation")
                ))

            ChaquopyLogger.info(f"📁 Arquivo final localizado: {final_filename}", category="STORAGE")

            # Valores de reserva: se _resolve_metadata levantar, o retorno ainda
            # precisa deles (antes era NameError e o download já feito virava falha).
            titulo_editado = (title or "").strip()
            resolved_title = titulo_editado or downloaded_info.get("title")
            resolved_artist, resolved_album = artist, album
            tags_injected = False
            try:
                ChaquopyLogger.info("🎨 Iniciando injeção de metadados e capa...", category="FLOW")
                # Título editado no app tem prioridade; vazio cai no do YouTube.
                resolved_title, resolved_artist, resolved_album = _resolve_metadata(
                    titulo_editado or downloaded_info.get("title", "Sem título"), artist, album, downloaded_info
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
    finally:
        limpar_copias_de_cookies(copia_cookies)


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


def _resolve_downloaded_files(ydl, entries, format_type):
    # Par (filepath, info): fica alinhado com a entry válida mesmo quando entries
    # contém None (vídeos indisponíveis).
    pares = ((_find_downloaded_file(ydl.prepare_filename(entry), format_type), entry) for entry in entries or [] if entry)
    return [(filepath, entry) for filepath, entry in pares if filepath and os.path.exists(filepath)]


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


def _find_downloaded_file(orig_filename, format_type):
    if os.path.exists(orig_filename):
        return orig_filename

    base_name = os.path.splitext(orig_filename)[0]
    dir_name = os.path.dirname(orig_filename)
    extensions = (
        (".m4a", ".webm", ".mp3", ".flac", ".wav", ".aac", ".ogg", ".opus") if format_type == "audio"
        else (".mp4", ".mkv", ".webm", ".avi")
    )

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
