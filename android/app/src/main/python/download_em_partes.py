"""Download em várias conexões por HTTP Range, extração com yt-dlp e FixupM4a do DASH.

As chamadas entre funções que os testes trocam (download._baixar_em_partes, etc.) passam pelo
módulo download, para que mock.patch.object(download, ...) continue valendo após a divisão.
"""
import os
import time

from logger import ChaquopyLogger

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
    import download

    if partes <= 1 or not hasattr(ydl, "process_ie_result"):
        return ydl.extract_info(url, download=True)
    info = ydl.extract_info(url, download=False)
    if not info:
        return info
    alvo = download._alvo_em_partes(info) if info.get("_type") != "playlist" else None
    if alvo:
        import ssl
        contexto = ssl.create_default_context(cafile=ca_cert) if ca_cert else None
        destino = ydl.prepare_filename(info)
        if download._baixar_em_partes(destino=destino, partes=partes, ao_progredir=ao_progredir,
                                      contexto_ssl=contexto, **alvo):
            ChaquopyLogger.info(f"Baixado em {partes} conexoes: {os.path.basename(destino)}", category="FLOW")
            download._corrigir_m4a_dash(ydl, info, destino)
    return ydl.process_ie_result(info, download=True)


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
    import download

    tamanho = info.get("filesize") or 0
    if info.get("protocol") not in ("http", "https") or not info.get("url") or info.get("requested_formats"):
        return None
    if tamanho < download._MINIMO_PARA_DIVIDIR:
        return None
    return {"url": info["url"], "cabecalhos": dict(info.get("http_headers") or {}), "tamanho": int(tamanho),
            "disponivel_em": download._disponivel_em(info),
            "teto": (info.get("downloader_options") or {}).get("http_chunk_size") or download._TETO_POR_PEDIDO}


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

    import download

    faixas = download._faixas(tamanho, partes, teto or download._TETO_POR_PEDIDO)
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
        with urllib.request.urlopen(pedido, timeout=60, context=contexto_ssl) as resposta, open(parte, "r+b") as f:
            if resposta.status != 206:
                raise IOError(f"servidor ignorou o Range (HTTP {resposta.status})")
            alcance = resposta.headers.get("Content-Range")
            if alcance and not alcance.startswith(f"bytes {ini}-{fim}/"):
                raise IOError(f"servidor respondeu outro intervalo: {alcance}")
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

    parte = destino + ".part"
    try:
        download._esperar_o_anuncio(disponivel_em, relogio or time.time, dormir or time.sleep)
        with open(parte, "wb") as f:
            f.truncate(tamanho)
        conexoes = max(1, min(partes, len(faixas)))
        with ThreadPoolExecutor(max_workers=conexoes) as executor:
            futuros = [executor.submit(conexao) for _ in range(conexoes)]
        erros = [f.exception() for f in futuros if f.exception()]
        if erros:
            raise erros[0]
        if os.path.getsize(parte) != tamanho:
            raise IOError("tamanho final diferente do esperado")
        os.replace(parte, destino)
        return True
    except Exception as e:
        ChaquopyLogger.debug(f"Download em partes desistiu ({e}); usando o normal do yt-dlp", category="FLOW")
        try:
            os.remove(parte)
        except OSError:
            pass
        try:
            if os.path.getsize(destino) != tamanho:
                os.remove(destino)
        except OSError:
            pass
        return False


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
    import download

    if info.get("container") != "m4a_dash":
        return
    try:
        # vcodec/acodec decidem se e audio: sem eles o pos-processador acha que e video e pula.
        download._pos_processador_m4a(ydl, modulo)(ydl).run({
            "filepath": destino, "container": "m4a_dash", "__files_to_move": {},
            "vcodec": info.get("vcodec") or "none", "acodec": info.get("acodec") or "mp4a",
        })
    except Exception as e:
        ChaquopyLogger.debug(f"FixupM4a do download em partes falhou ({e}); baixando normal", category="FLOW")
        try:
            os.remove(destino)
        except OSError:
            pass
