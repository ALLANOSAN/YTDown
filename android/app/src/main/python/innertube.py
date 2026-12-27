"""Caminho rapido do download: um POST direto ao youtubei/v1/player.

O extract_info do yt-dlp leva ~3 s por musica em 8 pedidos (pagina, player JS, desafio
JS, clientes tv/visionos). Um pedido direto ao player de um cliente que devolve URL pronta
leva ~0,2 s (medido em 24/12/2026). Nada aqui fixa versao, User-Agent nem politica de
cliente: tudo e lido do INNERTUBE_CLIENTS do yt-dlp CARREGADO, que o app atualiza em runtime
(runtime.py). Cada update do yt-dlp atualiza tambem este caminho.

Qualquer duvida (status diferente de OK, formato com signatureCipher ou sem URL, erro de
rede) devolve None e o download segue pelo yt-dlp, que continua sendo a referencia.

As decisoes ficam em funcoes puras (ordem_dos_clientes, montar_pedido, motivo_da_recusa,
escolher_formato, montar_info), testadas com respostas reais gravadas em
tests/respostas_do_player/. So buscar_info faz rede, e o POST e injetavel.

A divisao em modulos deixa credencial, tokens, clientes, pedido e extractor_args em
innertube_clientes.py, e a leitura/montagem da resposta em innertube_info.py; este arquivo
reexporta tudo para manter a API e os pontos de patch.
"""
import copy
import json
import threading
import urllib.request

from logger import ChaquopyLogger

from innertube_clientes import (
    ACEITA_TOKEN_ANDROID,
    ACEITA_TOKEN_WEB,
    CACHE_DE_CLIENTES,
    CacheDeClientes,
    _exige_gvs,
    _nome_do_cliente,
    _para_yt_dlp,
    _pede,
    _politica_gvs_https,
    _pot_para,
    _token_de_player,
    _token_para,
    _usa_token_de_player,
    argumentos_do_extrator,
    clientes_do_yt_dlp,
    ler_credencial,
    montar_pedido,
    ordem_dos_clientes,
    ordenar_com_preferido,
    resumo_do_token,
)
from innertube_info import (
    CLIENTES_QUE_DETECTAM_BOT,
    _DESCRICAO_AUTO_GERADA,
    _ID_DO_VIDEO,
    _MENSAGENS_DE_BOT_CHECK,
    _MENSAGENS_DE_BOT_CHECK_NORMALIZADAS,
    _PRONTO,
    _SUFIXO_TOPIC,
    _TETO_POR_PEDIDO,
    _codecs,
    _com_pot,
    _mime,
    _mensagem_de_bot_check,
    _sem_topic,
    campos_da_descricao,
    eh_bot_check,
    escolher_formato,
    frase_de_bot_check,
    id_do_video,
    montar_info,
    motivo_da_recusa,
    resumo_dos_formatos,
    texto_de_bot_check,
)

_TEMPO_LIMITE = 15

# Diagnostico do ultimo buscar_info: alimenta os campos caminho/cliente/bot_check do
# download_video (tela de diagnostico do app). So nomes de cliente e motivos de recusa do
# YouTube; nunca token, URL assinada nem credencial. O estado por thread evita que downloads
# simultaneos leiam o cliente um do outro; o ultimo global serve para quem chama fora do fluxo.
_TRAVA_DO_DIAGNOSTICO = threading.Lock()
_ULTIMO_DIAGNOSTICO = {}
_DIAGNOSTICO_DA_THREAD = threading.local()


def _diagnostico_vazio():
    return {"cliente": None, "tentados": [], "recusas": [], "bot_check": False, "bot_check_motivo": None}


def limpar_diagnostico():
    """Zera o diagnostico do caminho rapido desta thread e o ultimo global."""
    _DIAGNOSTICO_DA_THREAD.atual = _diagnostico_vazio()
    with _TRAVA_DO_DIAGNOSTICO:
        _ULTIMO_DIAGNOSTICO.clear()
        _ULTIMO_DIAGNOSTICO.update(_diagnostico_vazio())


def _publicar_diagnostico(coleta):
    _DIAGNOSTICO_DA_THREAD.atual = copy.deepcopy(coleta)
    with _TRAVA_DO_DIAGNOSTICO:
        _ULTIMO_DIAGNOSTICO.clear()
        _ULTIMO_DIAGNOSTICO.update(copy.deepcopy(coleta))


def diagnostico_do_caminho_rapido():
    """Ultimo diagnostico do buscar_info desta thread (ou o global), em copia."""
    atual = getattr(_DIAGNOSTICO_DA_THREAD, "atual", None)
    if atual is None:
        with _TRAVA_DO_DIAGNOSTICO:
            atual = copy.deepcopy(_ULTIMO_DIAGNOSTICO) if _ULTIMO_DIAGNOSTICO else _diagnostico_vazio()
    return copy.deepcopy(atual)


def _anotar_recusa(coleta, nome, motivo, bot_check=False):
    coleta["recusas"].append({"cliente": nome, "motivo": motivo, "bot_check": bot_check})
    if bot_check:
        coleta["bot_check"] = True
        if coleta["bot_check_motivo"] is None:
            coleta["bot_check_motivo"] = motivo


def _postar(url, corpo, cabecalhos, contexto_ssl=None):
    pedido = urllib.request.Request(url, data=json.dumps(corpo).encode("utf-8"), headers=cabecalhos, method="POST")
    with urllib.request.urlopen(pedido, timeout=_TEMPO_LIMITE, context=contexto_ssl) as resposta:
        return json.loads(resposta.read().decode("utf-8"))


def tem_anuncio(resposta):
    """A resposta traz anuncio (adPlacements/adSlots)? Com anuncio antes do video o
    googlevideo devolve 403 ate ele acabar."""
    return bool(resposta.get("adPlacements") or resposta.get("adSlots"))


def _prazo(resposta, video_id, nome, prazo_do_anuncio):
    """(available_at, motivo da recusa). O calculo e o do yt-dlp carregado
    (_get_available_at_timestamp): sem ele, resposta com anuncio e recusada, porque nao
    da para saber quanto esperar e as partes levariam 403."""
    if prazo_do_anuncio is None:
        return None, ("anuncio na resposta e sem como calcular a espera" if tem_anuncio(resposta) else None)
    try:
        return prazo_do_anuncio(resposta, video_id, nome), None
    except Exception as e:
        return None, f"calculo da espera do anuncio falhou ({type(e).__name__}: {e})"


def buscar_info(video_id, credencial, clientes, codec, postar=None, contexto_ssl=None, prazo_do_anuncio=None,
                cache=None):
    """Tenta os clientes de ordem_dos_clientes ate um devolver o audio com URL pronta.

    [prazo_do_anuncio](resposta, video_id, cliente) -> timestamp: o
    _get_available_at_timestamp do extrator do yt-dlp; vai como available_at no formato.
    [cache] (CacheDeClientes) poe o cliente que ja funcionou neste video/codec na frente. Sem
    ele (o padrao) a tentativa e sempre pela ordem pura, o que mantem as funcoes testaveis.
    Devolve a info para o process_ie_result, ou None (motivo de cada cliente no log de debug).
    """
    coleta = _diagnostico_vazio()
    if not video_id or not clientes:
        _publicar_diagnostico(coleta)
        return None
    credencial = credencial or {}
    postar = postar or (lambda url, corpo, cab: _postar(url, corpo, cab, contexto_ssl))
    chave_do_cache = (video_id, codec)
    ordem = ordem_dos_clientes(clientes, credencial)
    ordem = ordenar_com_preferido(ordem, cache.preferido(chave_do_cache) if cache else None)
    ChaquopyLogger.debug(
        f"Caminho rapido {video_id}: clientes {ordem}, gvs={resumo_do_token(credencial.get('po_token_gvs'))}, "
        f"player={resumo_do_token(credencial.get('po_token_player'))}, "
        f"android={resumo_do_token(credencial.get('po_token_android'))}", category="NETWORK")
    for nome in ordem:
        cfg = clientes[nome]
        coleta["tentados"].append(nome)
        try:
            url, corpo, cabecalhos = montar_pedido(cfg, video_id, credencial)
            resposta = postar(url, corpo, cabecalhos)
        except Exception as e:
            ChaquopyLogger.debug(f"Caminho rapido {nome}: pedido falhou ({type(e).__name__}: {e})", category="NETWORK")
            _anotar_recusa(coleta, nome, f"pedido falhou ({type(e).__name__})")
            continue
        cliente_do_pedido = _nome_do_cliente(cfg)
        motivo = motivo_da_recusa(
            resposta if isinstance(resposta, dict) else {}, video_id, cliente_do_pedido)
        if motivo:
            ChaquopyLogger.debug(f"Caminho rapido {nome}: {motivo}", category="NETWORK")
            _anotar_recusa(coleta, nome, motivo, bot_check=eh_bot_check(resposta, cliente_do_pedido))
            continue
        disponivel_em, motivo = _prazo(resposta, video_id, nome, prazo_do_anuncio)
        if motivo:
            ChaquopyLogger.debug(f"Caminho rapido {nome}: {motivo}", category="NETWORK")
            _anotar_recusa(coleta, nome, motivo)
            continue
        formato = escolher_formato(resposta, codec)
        if not formato:
            ChaquopyLogger.debug(
                f"Caminho rapido {nome}: nenhum audio {codec} com URL direta ({resumo_dos_formatos(resposta)})",
                category="NETWORK")
            _anotar_recusa(coleta, nome, f"nenhum audio {codec} com URL direta")
            continue
        try:
            info = montar_info(resposta, formato, cfg["INNERTUBE_CONTEXT"].get("client", {}).get("userAgent"),
                               _pot_para(cfg, credencial), disponivel_em)
        except Exception as e:
            ChaquopyLogger.debug(f"Caminho rapido {nome}: resposta estranha ({e})", category="NETWORK")
            _anotar_recusa(coleta, nome, f"resposta estranha ({type(e).__name__})")
            continue
        if cache:
            cache.lembrar(chave_do_cache, nome)
        coleta["cliente"] = nome
        _publicar_diagnostico(coleta)
        ChaquopyLogger.info(
            f"Caminho rapido: {nome} deu o formato {formato['itag']} (pot={'sim' if _pot_para(cfg, credencial) else 'nao'}, "
            f"player={'sim' if _usa_token_de_player(cfg, credencial) else 'nao'}; {resumo_dos_formatos(resposta)})",
            category="NETWORK")
        return info
    _publicar_diagnostico(coleta)
    return None
