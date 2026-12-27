"""Caminho rápido de download: pedido direto ao player via innertube.

O download das partes e o FixupM4a são chamados pelo módulo download para preservar os pontos
de patch (download._baixar_em_partes, download._corrigir_m4a_dash, ...) usados nos testes.
"""
import os

import innertube
from logger import ChaquopyLogger


def _baixar_pelo_caminho_rapido(ydl, modulo, url, credencial, codec, partes, ao_progredir, ca_cert=None):
    """Pedido direto ao player (~0,2 s) no lugar do extract_info (~3 s), com o PO token da WebView
    se houver (sem ele, so os clientes que nao exigem token).

    O acabamento e o mesmo do _extrair_e_baixar: baixa em [partes] conexoes no nome que o
    yt-dlp daria, roda o FixupM4a e entrega a info (com um formato so) ao process_ie_result,
    que acha o arquivo pronto e so faz o pos-processamento (extrair audio) e devolve a info
    processada. Arquivo final, nome e tags saem pelo mesmo codigo do fluxo de sempre.
    Qualquer falha devolve None (sem deixar arquivo) e quem chama segue pelo yt-dlp.
    """
    import download

    if not hasattr(ydl, "process_ie_result"):
        return None
    try:
        import ssl
        contexto = ssl.create_default_context(cafile=ca_cert) if ca_cert else None
        info = innertube.buscar_info(
            innertube.id_do_video(url), credencial, innertube.clientes_do_yt_dlp(modulo), codec, contexto_ssl=contexto,
            prazo_do_anuncio=download._prazo_do_anuncio(ydl), cache=innertube.CACHE_DE_CLIENTES)
        if not info:
            return None
        formato = info["formats"][0]
        destino = ydl.prepare_filename({**info, **formato})
        conexoes = partes if formato["filesize"] >= download._MINIMO_PARA_DIVIDIR else 1
        if not download._baixar_em_partes(formato["url"], formato["http_headers"], formato["filesize"], destino,
                                         partes=conexoes, ao_progredir=ao_progredir, contexto_ssl=contexto,
                                         disponivel_em=formato.get("available_at"),
                                         teto=(formato.get("downloader_options") or {}).get("http_chunk_size")):
            return None
        download._corrigir_m4a_dash(ydl, formato, destino, modulo)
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
