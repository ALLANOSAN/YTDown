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


# Áudio que o YouTube já entrega pronto em cada formato. "bestaudio" escolhe o Opus
# (251) mesmo com o M4A (140) disponível, e o ffmpeg reconvertia a música inteira
# (medido: ~4,5 s por faixa de 3:23, contra ~0,2 s só copiando). Sem ela, o melhor áudio.
_FORMATO_PRONTO = {
    "m4a": "bestaudio[ext=m4a]",
    "aac": "bestaudio[ext=m4a]",
    "opus": "bestaudio[acodec=opus]",
}

_TENTATIVAS_DE_DOWNLOAD = 3

# Varias conexoes por arquivo, como o SnapTube (download_threads_per_task = 4 no codigo dele): o
# YouTube limita a velocidade por conexao, e o yt-dlp baixa arquivo comum numa conexao so.
_PARTES_POR_ARQUIVO = 4
_MINIMO_PARA_DIVIDIR = 512 * 1024
# Maior pedido Range: o http_chunk_size que o yt-dlp poe nos formatos do YouTube (10 MiB). O
# googlevideo estrangula pedido maior (medido em 24/12/2026: 10 MB em 0,2 s; 25 MB a ~34 KB/s).
_TETO_POR_PEDIDO = 10 * 1024 * 1024


def _extrair_e_baixar(ydl, url, partes, ao_progredir, ca_cert=None):
    """Extrai com o yt-dlp e, se der, baixa o arquivo em [partes] conexoes antes de ele seguir.

    O yt-dlp acha o arquivo ja baixado ("has already been downloaded") e faz so o acabamento
    (FixupM4a, extrair audio). Sem condicao (formato fragmentado, sem tamanho, 1 parte, duble de
    teste sem process_ie_result), o download e o normal do yt-dlp, sem extrair duas vezes.
    """
    if partes <= 1 or not hasattr(ydl, "process_ie_result"):
        return ydl.extract_info(url, download=True)
    info = ydl.extract_info(url, download=False)
    if not info:
        return info
    alvo = _alvo_em_partes(info) if info.get("_type") != "playlist" else None
    if alvo:
        import ssl
        contexto = ssl.create_default_context(cafile=ca_cert) if ca_cert else None
        destino = ydl.prepare_filename(info)
        if _baixar_em_partes(destino=destino, partes=partes, ao_progredir=ao_progredir, contexto_ssl=contexto, **alvo):
            ChaquopyLogger.info(f"Baixado em {partes} conexoes: {os.path.basename(destino)}", category="FLOW")
            _corrigir_m4a_dash(ydl, info, destino)
    return ydl.process_ie_result(info, download=True)


def _baixar_pelo_caminho_rapido(ydl, modulo, url, credencial, codec, partes, ao_progredir, ca_cert=None):
    """Pedido direto ao player (~0,2 s) no lugar do extract_info (~3 s), com o PO token da WebView
    se houver (sem ele, so os clientes que nao exigem token).

    O acabamento e o mesmo do _extrair_e_baixar: baixa em [partes] conexoes no nome que o
    yt-dlp daria, roda o FixupM4a e entrega a info (com um formato so) ao process_ie_result,
    que acha o arquivo pronto e so faz o pos-processamento (extrair audio) e devolve a info
    processada. Arquivo final, nome e tags saem pelo mesmo codigo do fluxo de sempre.
    Qualquer falha devolve None (sem deixar arquivo) e quem chama segue pelo yt-dlp.
    """
    if not hasattr(ydl, "process_ie_result"):
        return None
    try:
        import ssl
        contexto = ssl.create_default_context(cafile=ca_cert) if ca_cert else None
        info = innertube.buscar_info(
            innertube.id_do_video(url), credencial, innertube.clientes_do_yt_dlp(modulo), codec, contexto_ssl=contexto,
            prazo_do_anuncio=_prazo_do_anuncio(ydl), cache=innertube.CACHE_DE_CLIENTES)
        if not info:
            return None
        formato = info["formats"][0]
        destino = ydl.prepare_filename({**info, **formato})
        conexoes = partes if formato["filesize"] >= _MINIMO_PARA_DIVIDIR else 1
        if not _baixar_em_partes(formato["url"], formato["http_headers"], formato["filesize"], destino,
                                 partes=conexoes, ao_progredir=ao_progredir, contexto_ssl=contexto,
                                 disponivel_em=formato.get("available_at"),
                                 teto=(formato.get("downloader_options") or {}).get("http_chunk_size")):
            return None
        _corrigir_m4a_dash(ydl, formato, destino, modulo)
        if not os.path.exists(destino):
            return None
        ChaquopyLogger.info(f"Caminho rapido: baixado em {conexoes} conexoes sem o extract_info", category="FLOW")
        return ydl.process_ie_result(info, download=True)
    except Exception as e:
        ChaquopyLogger.debug(f"Caminho rapido desistiu ({type(e).__name__}: {e}); seguindo pelo yt-dlp", category="FLOW")
        return None


def _prazo_do_anuncio(ydl):
    """O _get_available_at_timestamp do extrator do YouTube do yt-dlp carregado, ou None.

    E a mesma conta que o yt-dlp faz para gravar o available_at (duracao do anuncio antes do
    video, ou o tempo ate poder pula-lo). Sem ela o innertube recusa resposta com anuncio.
    """
    try:
        calcular = getattr(ydl.get_info_extractor("Youtube"), "_get_available_at_timestamp", None)
    except Exception as e:
        ChaquopyLogger.debug(f"Extrator do YouTube indisponivel ({type(e).__name__}: {e})", category="FLOW")
        return None
    return calcular if callable(calcular) else None


def _pos_processador_m4a(ydl, modulo):
    """O FFmpegFixupM4aPP do mesmo yt-dlp do [ydl], sem depender do sys.modules.

    Uma atualizacao em runtime (runtime._descarregar_yt_dlp) limpa o sys.modules no meio de um
    download; o pacote [modulo] e o modulo do YoutubeDL continuam vivos. Primeiro o [modulo]
    recebido; senao, o nome que o proprio YoutubeDL.py importou do pacote dele.
    """
    classe = getattr(getattr(modulo, "postprocessor", None), "FFmpegFixupM4aPP", None)
    if classe is None:
        classe = type(ydl).__init__.__globals__.get("FFmpegFixupM4aPP")
    if classe is None:
        raise LookupError("FFmpegFixupM4aPP nao achado no yt-dlp carregado")
    return classe


def _corrigir_m4a_dash(ydl, info, destino, modulo=None):
    """O FixupM4a que o yt-dlp faria: com o arquivo ja baixado ele o pula, e o m4a ficava DASH
    fragmentado (ftyp=dash), que nem todo player toca. Usa o mesmo pos-processador do yt-dlp
    (do pacote que esta carregado, inclusive o atualizado em runtime). Falhou: apaga e o yt-dlp
    baixa do jeito normal."""
    if info.get("container") != "m4a_dash":
        return
    try:
        # vcodec/acodec decidem se e audio: sem eles o pos-processador acha que e video e pula.
        _pos_processador_m4a(ydl, modulo)(ydl).run({
            "filepath": destino, "container": "m4a_dash", "__files_to_move": {},
            "vcodec": info.get("vcodec") or "none", "acodec": info.get("acodec") or "mp4a",
        })
    except Exception as e:
        ChaquopyLogger.debug(f"FixupM4a do download em partes falhou ({e}); baixando normal", category="FLOW")
        try:
            os.remove(destino)
        except OSError:
            pass


def _disponivel_em(info):
    """O available_at mais tarde dos formatos (como o downloader do yt-dlp), ou None.

    Com anuncio antes do video o YouTube grava em cada formato quando ele libera o arquivo;
    antes disso o googlevideo devolve HTTP 403.
    """
    return max((f.get("available_at") or 0 for f in info.get("requested_formats") or [info]), default=0) or None


def _alvo_em_partes(info):
    """Argumentos do _baixar_em_partes (url, cabecalhos, tamanho, disponivel_em, teto) se o formato
    escolhido da para baixar em pedacos, senao None.

    So arquivo comum por HTTP(S) com tamanho conhecido: fragmentado (m3u8/dash), video+audio
    separados (requested_formats) ou pequeno demais ficam com o download normal do yt-dlp.
    """
    tamanho = info.get("filesize") or 0
    if info.get("protocol") not in ("http", "https") or not info.get("url") or info.get("requested_formats"):
        return None
    if tamanho < _MINIMO_PARA_DIVIDIR:
        return None
    return {"url": info["url"], "cabecalhos": dict(info.get("http_headers") or {}), "tamanho": int(tamanho),
            "disponivel_em": _disponivel_em(info),
            "teto": (info.get("downloader_options") or {}).get("http_chunk_size") or _TETO_POR_PEDIDO}


def _esperar_o_anuncio(disponivel_em, relogio, dormir):
    """Dorme ate o [disponivel_em] (+1 s de folga), como o "Sleeping N seconds as required by
    the site" do yt-dlp. Ja passou (ou sem anuncio): nao dorme."""
    falta = (disponivel_em or 0) - relogio()
    if falta > 0:
        ChaquopyLogger.info(f"Esperando {falta + 1:.1f} s do anuncio antes de baixar (available_at)", category="FLOW")
        dormir(falta + 1)


def _faixas(tamanho, partes, teto):
    """Faixas (ini, fim) que cobrem [tamanho] bytes: [partes] iguais, mas nenhuma maior que [teto].

    Arquivo pequeno sai em 4 faixas (uma por conexao); arquivo grande sai em N faixas de ate
    [teto], que as conexoes vao pegando de uma fila.
    """
    passo = max(1, min(-(-tamanho // max(1, partes)), teto))
    return [(ini, min(ini + passo, tamanho) - 1) for ini in range(0, tamanho, passo)]


def _baixar_em_partes(url, cabecalhos, tamanho, destino, partes=_PARTES_POR_ARQUIVO, ao_progredir=None, contexto_ssl=None,
                      disponivel_em=None, teto=None, relogio=None, dormir=None):
    """Baixa [url] em pedidos Range direto no [destino], [partes] conexoes ao mesmo tempo. True se deu certo.

    [teto]: maior pedido Range (o http_chunk_size do yt-dlp, 10 MiB): o googlevideo estrangula
    pedido maior (medido: 10 MB em 0,2 s; 25 MB a ~34 KB/s, sem terminar em 10 min). O arquivo
    vira N faixas de ate [teto], numa fila consumida pelas [partes] conexoes.
    [disponivel_em]: available_at do formato; antes dele o googlevideo da 403, entao espera.

    Qualquer problema (servidor sem Range, tamanho diferente, erro de rede) para as outras
    conexoes, apaga o arquivo e devolve False: quem chama volta para o download normal do yt-dlp.
    """
    import threading
    import urllib.request
    from concurrent.futures import ThreadPoolExecutor

    faixas = _faixas(tamanho, partes, teto or _TETO_POR_PEDIDO)
    fila = iter(faixas)
    trava = threading.Lock()
    # Sinal compartilhado: uma conexao falhou, as outras param no proximo bloco.
    parar = threading.Event()
    baixados = [0]
    ultimo = [-1]

    def avisar(n):
        with trava:
            baixados[0] += n
            pct = baixados[0] * 100 // tamanho
            if ao_progredir and pct > ultimo[0]:
                ultimo[0] = pct
                ao_progredir(pct)

    def proxima():
        with trava:
            return next(fila, None)

    def baixar_faixa(ini, fim):
        pedido = urllib.request.Request(url, headers={**cabecalhos, "Range": f"bytes={ini}-{fim}"})
        with urllib.request.urlopen(pedido, timeout=60, context=contexto_ssl) as resposta, open(destino, "r+b") as f:
            if resposta.status != 206:
                raise IOError(f"servidor ignorou o Range (HTTP {resposta.status})")
            f.seek(ini)
            restante = fim - ini + 1
            while restante > 0:
                if parar.is_set():
                    raise IOError("outra conexao falhou")
                bloco = resposta.read(min(256 * 1024, restante))
                if not bloco:
                    raise IOError("conexao terminou antes do fim da parte")
                f.write(bloco)
                restante -= len(bloco)
                avisar(len(bloco))

    def conexao():
        try:
            while not parar.is_set():
                faixa = proxima()
                if faixa is None:
                    return
                baixar_faixa(*faixa)
        except Exception:
            parar.set()
            raise

    try:
        _esperar_o_anuncio(disponivel_em, relogio or time.time, dormir or time.sleep)
        with open(destino, "wb") as f:
            f.truncate(tamanho)
        conexoes = max(1, min(partes, len(faixas)))
        with ThreadPoolExecutor(max_workers=conexoes) as executor:
            futuros = [executor.submit(conexao) for _ in range(conexoes)]
        erros = [f.exception() for f in futuros if f.exception()]
        if erros:
            raise erros[0]
        return os.path.getsize(destino) == tamanho
    except Exception as e:
        ChaquopyLogger.debug(f"Download em partes desistiu ({e}); usando o normal do yt-dlp", category="FLOW")
        try:
            os.remove(destino)
        except OSError:
            pass
        return False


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
    return ydl_opts, None


def _build_download_options(ydl_opts, format_type, selected_format, quality, has_ffmpeg, output_path):
    if format_type == "audio":
        return _build_audio_download_options(ydl_opts, selected_format, quality, has_ffmpeg, output_path)
    return _build_video_download_options(ydl_opts, selected_format, quality, has_ffmpeg)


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
            ChaquopyLogger.debug(f"🔐 CA bundle configurado: {cacert_path}", category="NETWORK")

    if has_ffmpeg:
        _ffmpeg_options(ydl_opts, native_lib_dir, app_files_dir, ffmpeg_bin)
    _motor_de_js(ydl_opts, native_lib_dir)
    _pasta_de_cache(ydl_opts, app_files_dir)

    ydl_opts, output_path = _build_download_options(
        ydl_opts, format_type, (selected_format or "").strip().lower(), quality, has_ffmpeg, output_path
    )

    try:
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
                if rapido and tentativa == 1:
                    downloaded_info = _baixar_pelo_caminho_rapido(
                        ydl, modulo, url, credencial, _resolve_audio_codec((selected_format or "").strip().lower(), quality),
                        partes, avisar_progresso, ydl_opts.get("ca_cert"))
                if not downloaded_info:
                    downloaded_info = _extrair_e_baixar(ydl, url, partes, avisar_progresso, ydl_opts.get("ca_cert"))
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
