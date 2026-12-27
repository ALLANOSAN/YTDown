"""Caminho rapido: um pedido direto ao youtubei/v1/player em vez do extract_info inteiro.

Medido em 24/12/2026: o extract_info do yt-dlp leva ~3 s por musica em 8 pedidos
(pagina, player JS, desafio JS, clientes tv/visionos); um POST direto ao player leva
~0,2 s. As respostas em respostas_do_player/ sao reais (do mesmo dia), com URLs,
IP e visitorData trocados por valores de exemplo:

- ios_producer_ok: OK, 140 (m4a) com URL direta, sem PO token nenhum.
- ios_sem_url: OK, mas os adaptiveFormats vem sem url e sem signatureCipher.
- android_vr_login_required: "Sign in to confirm you're not a bot".
"""
import copy
import enum
import json
import os
import sys
import unittest
import urllib.parse
from types import SimpleNamespace

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import innertube  # noqa: E402

PASTA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "respostas_do_player")


def _resposta(nome):
    with open(os.path.join(PASTA, nome + ".json"), encoding="utf-8") as f:
        return json.load(f)


def _politica(required=False, recommended=False, not_required_with_player_token=False):
    return SimpleNamespace(required=required, recommended=recommended,
                           not_required_with_player_token=not_required_with_player_token)


class _Protocolo(enum.Enum):
    # Igual ao StreamingProtocol do yt-dlp: a chave da politica e um enum.
    HTTPS = "https"
    HLS = "hls"


def _cliente(nome, versao="1.0", js=False, auth=False, gvs=None, player=None, prioridade=0, ua="UA/1", web=False):
    # Mesmo formato do INNERTUBE_CLIENTS do yt-dlp (depois do build_innertube_clients).
    return {
        "INNERTUBE_CONTEXT": {"client": {"clientName": nome, "clientVersion": versao, "userAgent": ua, "hl": "en"}},
        "INNERTUBE_CONTEXT_CLIENT_NAME": 5,
        "INNERTUBE_HOST": "www.youtube.com",
        "REQUIRE_JS_PLAYER": js,
        "REQUIRE_AUTH": auth,
        "GVS_PO_TOKEN_POLICY": {_Protocolo.HLS: _politica(), _Protocolo.HTTPS: gvs or _politica()},
        "PLAYER_PO_TOKEN_POLICY": player or _politica(),
        "PLAYER_PARAMS": None,
        "priority": prioridade,
        # web=True: cliente do WEBPO_CLIENTS, para o qual o token da WebView vale.
        innertube.ACEITA_TOKEN_WEB: web,
        # Fora do WEBPO_CLIENTS: cliente de app, que aceita o token de integridade Android.
        innertube.ACEITA_TOKEN_ANDROID: not web,
    }


CREDENCIAL = {"visitor_data": "VISITANTE123", "po_token_gvs": "R1ZTVE9LRU4tMTIzNDU2Nzg=",
              "po_token_player": "UExBWUVSLTk4NzY1NDMy", "po_token_android": None}
SO_GVS = {"visitor_data": "VISITANTE123", "po_token_gvs": "R1ZTVE9LRU4tMTIzNDU2Nzg=",
          "po_token_player": None, "po_token_android": None}
# Base64 url-safe sem padding, como sai do Kotlin (18 chars: o yt-dlp precisa do padding "==").
INTEGRIDADE = "QU5EUk9JRC1UT0tFTg"
CREDENCIAL_ANDROID = {"visitor_data": "VISITANTE123", "po_token_gvs": None,
                      "po_token_player": None, "po_token_android": INTEGRIDADE}
CREDENCIAL_COMPLETA = {**CREDENCIAL, "po_token_android": INTEGRIDADE}


class TestCredencial(unittest.TestCase):

    def test_le_o_json_do_kotlin(self):
        self.assertEqual(innertube.ler_credencial(json.dumps(CREDENCIAL_COMPLETA)), CREDENCIAL_COMPLETA)

    def test_json_sem_a_chave_android_vira_none(self):
        self.assertEqual(
            innertube.ler_credencial(json.dumps({"visitor_data": "v", "po_token_gvs": "GVS"})),
            {"visitor_data": "v", "po_token_gvs": "GVS", "po_token_player": None, "po_token_android": None},
        )

    def test_so_integridade_android_ja_e_credencial(self):
        self.assertEqual(
            innertube.ler_credencial(json.dumps({"visitor_data": "v", "po_token_android": INTEGRIDADE})),
            {"visitor_data": "v", "po_token_gvs": None, "po_token_player": None, "po_token_android": INTEGRIDADE},
        )

    def test_sem_credencial_ou_quebrada(self):
        for texto in (None, "", "{", "[]", json.dumps({"visitor_data": "x"}),
                      json.dumps({"visitor_data": "x", "po_token_gvs": None,
                                  "po_token_player": None, "po_token_android": None})):
            self.assertIsNone(innertube.ler_credencial(texto), texto)

    def test_token_player_nulo_vale(self):
        self.assertEqual(innertube.ler_credencial(json.dumps(SO_GVS))["po_token_player"], None)

    def test_resumo_nunca_mostra_mais_de_6_caracteres(self):
        self.assertEqual(innertube.resumo_do_token("ABCDEFGHIJKL"), "ABCDEF…")
        self.assertEqual(innertube.resumo_do_token(None), "-")


class TestIdDoVideo(unittest.TestCase):

    def test_formas_de_link(self):
        for url in ("https://www.youtube.com/watch?v=CF9fH1gttaw", "https://youtu.be/CF9fH1gttaw?si=x",
                    "https://music.youtube.com/watch?v=CF9fH1gttaw&list=OLAK", "https://youtube.com/shorts/CF9fH1gttaw"):
            self.assertEqual(innertube.id_do_video(url), "CF9fH1gttaw", url)

    def test_link_sem_video(self):
        self.assertIsNone(innertube.id_do_video("https://www.youtube.com/playlist?list=PL123"))


class TestOrdemDosClientes(unittest.TestCase):

    def setUp(self):
        exige_com_player = _politica(True, True, not_required_with_player_token=True)
        self.clientes = {
            "web": _cliente("WEB", js=True, gvs=_politica(True, True), prioridade=40, web=True),
            "web_creator": _cliente("WEB_CREATOR", js=True, auth=True),
            "android": _cliente("ANDROID", gvs=exige_com_player, player=_politica(recommended=True), prioridade=20),
            "ios": _cliente("IOS", gvs=exige_com_player, player=_politica(recommended=True), prioridade=10),
            "ios_producer": _cliente("IOS_PRODUCER", prioridade=10),
            "_interno": _cliente("X"),
            # Hipotetico: cliente WebPO que desse URL sem JS.
            "web_sem_js": _cliente("WEB_SEM_JS", gvs=_politica(True, True), prioridade=30, web=True),
        }

    def test_sem_token_so_quem_nao_exige(self):
        self.assertEqual(innertube.ordem_dos_clientes(self.clientes, {"visitor_data": None}), ["ios_producer"])

    def test_token_web_nao_serve_para_cliente_de_app(self):
        # O token da WebView e WebPO: android/ios exigem o de integridade Android e ficam de fora.
        self.assertEqual(innertube.ordem_dos_clientes(self.clientes, CREDENCIAL), ["ios_producer", "web_sem_js"])

    def test_token_de_integridade_libera_os_clientes_de_app(self):
        # O de integridade Android dispensa o GVS nos clientes de app (not_required_with_player_token).
        self.assertEqual(innertube.ordem_dos_clientes(self.clientes, CREDENCIAL_ANDROID),
                         ["ios_producer", "android", "ios"])

    def test_completa_tenta_primeiro_quem_nao_exige_e_respeita_a_prioridade(self):
        self.assertEqual(innertube.ordem_dos_clientes(self.clientes, CREDENCIAL_COMPLETA),
                         ["ios_producer", "web_sem_js", "android", "ios"])

    def test_so_o_token_de_player_basta_quando_a_politica_dispensa_o_gvs(self):
        so_player = {"visitor_data": "v", "po_token_gvs": None, "po_token_player": None,
                     "po_token_android": INTEGRIDADE}
        self.assertEqual(innertube.ordem_dos_clientes(self.clientes, so_player), ["ios_producer", "android", "ios"])

    def test_nunca_cliente_que_precisa_do_js_nem_de_login(self):
        ordem = innertube.ordem_dos_clientes(self.clientes, CREDENCIAL_COMPLETA)
        self.assertNotIn("web", ordem)
        self.assertNotIn("web_creator", ordem)
        self.assertNotIn("_interno", ordem)

    def test_com_os_clientes_do_yt_dlp_instalado(self):
        import yt_dlp
        clientes = innertube.clientes_do_yt_dlp(yt_dlp)
        ordem = innertube.ordem_dos_clientes(clientes, CREDENCIAL)
        self.assertTrue(ordem, "o yt-dlp instalado tem que oferecer algum cliente sem JS")
        for nome in ordem:
            self.assertFalse(clientes[nome]["REQUIRE_JS_PLAYER"], nome)
            self.assertFalse(clientes[nome]["REQUIRE_AUTH"], nome)
        # Lido do WEBPO_CLIENTS do yt-dlp: o token da WebView vale para web/mweb/tv, nao para app.
        self.assertTrue(clientes["web"][innertube.ACEITA_TOKEN_WEB])
        self.assertTrue(clientes["mweb"][innertube.ACEITA_TOKEN_WEB])
        self.assertFalse(clientes["web"][innertube.ACEITA_TOKEN_ANDROID])
        self.assertFalse(clientes["ios"][innertube.ACEITA_TOKEN_WEB])
        self.assertTrue(clientes["ios"][innertube.ACEITA_TOKEN_ANDROID])
        self.assertFalse(clientes["android_vr"][innertube.ACEITA_TOKEN_WEB])
        self.assertTrue(clientes["android_vr"][innertube.ACEITA_TOKEN_ANDROID])
        self.assertNotIn("android_vr", ordem)
        self.assertNotIn("ios", ordem)
        self.assertNotIn("android", ordem)
        # Com o token de integridade Android os clientes de app entram na ordem.
        com_integridade = innertube.ordem_dos_clientes(clientes, CREDENCIAL_ANDROID)
        for nome in ("android", "android_vr", "ios"):
            self.assertIn(nome, com_integridade)
        self.assertNotIn(innertube.ACEITA_TOKEN_WEB, yt_dlp.extractor.youtube._base.INNERTUBE_CLIENTS["web"],
                         "nao pode sujar o dicionario do yt-dlp")
        self.assertNotIn(innertube.ACEITA_TOKEN_ANDROID, yt_dlp.extractor.youtube._base.INNERTUBE_CLIENTS["ios"],
                         "nao pode sujar o dicionario do yt-dlp")

    def test_modulo_que_nao_e_o_yt_dlp(self):
        self.assertEqual(innertube.clientes_do_yt_dlp(object()), {})

    def test_sem_webpo_clients_nenhum_cliente_recebe_token(self):
        import sys
        import types
        pacote = "yt_dlp_falso_sem_webpo"
        nome = f"{pacote}.extractor.youtube._base"
        sys.modules[nome] = types.SimpleNamespace(INNERTUBE_CLIENTS={
            "android": _cliente("ANDROID", gvs=_politica(True, True), player=_politica(recommended=True)),
        })
        try:
            clientes = innertube.clientes_do_yt_dlp(types.SimpleNamespace(__name__=pacote))
        finally:
            sys.modules.pop(nome, None)
        self.assertFalse(clientes["android"][innertube.ACEITA_TOKEN_WEB])
        self.assertFalse(clientes["android"][innertube.ACEITA_TOKEN_ANDROID])


class TestPedido(unittest.TestCase):

    def setUp(self):
        self.cfg = _cliente("IOS", versao="21.26.4", ua="com.google.ios.youtube/21.26.4",
                            gvs=_politica(True, True, True), player=_politica(recommended=True))

    def test_contexto_e_cabecalhos_do_cliente(self):
        url, corpo, cab = innertube.montar_pedido(self.cfg, "CF9fH1gttaw", CREDENCIAL_ANDROID)

        self.assertEqual(url, "https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
        self.assertEqual(corpo["videoId"], "CF9fH1gttaw")
        self.assertEqual(corpo["context"]["client"]["clientName"], "IOS")
        self.assertEqual(corpo["context"]["client"]["clientVersion"], "21.26.4")
        self.assertEqual(corpo["context"]["client"]["visitorData"], "VISITANTE123")
        self.assertTrue(corpo["contentCheckOk"] and corpo["racyCheckOk"])
        self.assertEqual(cab["X-YouTube-Client-Name"], "5")
        self.assertEqual(cab["X-YouTube-Client-Version"], "21.26.4")
        self.assertEqual(cab["User-Agent"], "com.google.ios.youtube/21.26.4")
        self.assertEqual(cab["X-Goog-Visitor-Id"], "VISITANTE123")
        self.assertEqual(cab["Content-Type"], "application/json")

    def test_token_de_integridade_vai_no_service_integrity_dimensions(self):
        _, corpo, _ = innertube.montar_pedido(self.cfg, "x", CREDENCIAL_ANDROID)
        self.assertEqual(corpo["serviceIntegrityDimensions"], {"poToken": INTEGRIDADE})

    def test_token_web_nao_vai_para_cliente_de_app(self):
        _, corpo, _ = innertube.montar_pedido(self.cfg, "x", CREDENCIAL)
        self.assertNotIn("serviceIntegrityDimensions", corpo)

    def test_cliente_webpo_recebe_o_token_de_player_web(self):
        cfg = _cliente("WEB", js=True, player=_politica(recommended=True), web=True)
        _, corpo, _ = innertube.montar_pedido(cfg, "x", CREDENCIAL_COMPLETA)
        self.assertEqual(corpo["serviceIntegrityDimensions"], {"poToken": CREDENCIAL["po_token_player"]})

    def test_cliente_que_nao_usa_token_de_player_nao_recebe(self):
        _, corpo, _ = innertube.montar_pedido(_cliente("IOS_PRODUCER"), "x", CREDENCIAL_COMPLETA)
        self.assertNotIn("serviceIntegrityDimensions", corpo)

    def test_nao_altera_o_dicionario_do_yt_dlp(self):
        antes = copy.deepcopy(self.cfg["INNERTUBE_CONTEXT"])
        innertube.montar_pedido(self.cfg, "x", CREDENCIAL_COMPLETA)
        self.assertEqual(self.cfg["INNERTUBE_CONTEXT"], antes)


class TestRecusa(unittest.TestCase):

    def test_ok_passa(self):
        self.assertIsNone(innertube.motivo_da_recusa(_resposta("ios_producer_ok"), "CF9fH1gttaw"))

    def test_login_required(self):
        motivo = innertube.motivo_da_recusa(_resposta("android_vr_login_required"), "CF9fH1gttaw")
        self.assertIn("LOGIN_REQUIRED", motivo)

    def test_bot_check_conhecido_vira_bot_check_para_qualquer_cliente(self):
        motivo = innertube.motivo_da_recusa(_resposta("android_vr_login_required"), "CF9fH1gttaw", "ANDROID_VR")
        self.assertIn("bot check", motivo)
        self.assertIn("Sign in to confirm", motivo)
        self.assertIn("bot check", innertube.motivo_da_recusa(
            _resposta("android_vr_login_required"), "CF9fH1gttaw", "IOS_PRODUCER"))

    def test_bot_check_localizado_e_apostrofo_reto(self):
        for texto in ("Faça login para confirmar que você não é um bot",
                      "Sign in to confirm you're not a bot",
                      "请登录，以便我们确认你不是聊天机器人"):
            resposta = {"playabilityStatus": {"status": "LOGIN_REQUIRED", "reason": texto}}
            self.assertTrue(innertube.eh_bot_check(resposta), texto)
            self.assertIn("bot check", innertube.motivo_da_recusa(resposta, "x", "IOS_PRODUCER"))

    def test_login_required_sem_mensagem_conhecida_usa_o_errorscreen(self):
        resposta = {"playabilityStatus": {
            "status": "LOGIN_REQUIRED", "reason": "Mensagem nova do YouTube",
            "errorScreen": {"playerErrorMessageRenderer": {"subreason": {"runs": [
                {"text": "Confirme que voce"},
                {"text": "nao e um robo", "navigationEndpoint": {}},
            ]}}},
        }}
        # Só os clientes que o BOT_DETECT_TYPES do SnapTube vigia.
        for cliente in ("IOS", "ANDROID", "WEB", "MWEB", "WEB_EMBEDDED_PLAYER"):
            self.assertTrue(innertube.eh_bot_check(resposta, cliente), cliente)
        for cliente in ("IOS_PRODUCER", "ANDROID_VR", None):
            self.assertFalse(innertube.eh_bot_check(resposta, cliente), cliente)
        # Link de login no meio dos runs: e pedido de login de verdade, nao bot check.
        com_link = copy.deepcopy(resposta)
        com_link["playabilityStatus"]["errorScreen"]["playerErrorMessageRenderer"]["subreason"]["runs"][1][
            "navigationEndpoint"] = {"signInEndpoint": {"hint": {"hintId": "login"}}}
        self.assertFalse(innertube.eh_bot_check(com_link, "IOS"))
        # So um run: nao e bot check.
        so_um = copy.deepcopy(resposta)
        so_um["playabilityStatus"]["errorScreen"]["playerErrorMessageRenderer"]["subreason"]["runs"] = [
            {"text": "Confirme que voce nao e um robo"}]
        self.assertFalse(innertube.eh_bot_check(so_um, "IOS"))
        # Status que nao e LOGIN_REQUIRED nao entra na heuristica.
        outro = copy.deepcopy(resposta)
        outro["playabilityStatus"]["status"] = "UNPLAYABLE"
        self.assertFalse(innertube.eh_bot_check(outro, "IOS"))

    def test_outro_video_na_resposta(self):
        self.assertIn("outro video", innertube.motivo_da_recusa(_resposta("ios_producer_ok"), "AAAAAAAAAAA"))

    def test_ao_vivo(self):
        r = _resposta("ios_producer_ok")
        r["videoDetails"]["isLive"] = True
        self.assertIn("ao vivo", innertube.motivo_da_recusa(r, "CF9fH1gttaw"))


class TestEscolhaDoFormato(unittest.TestCase):

    def test_m4a_pega_o_140(self):
        f = innertube.escolher_formato(_resposta("ios_producer_ok"), "m4a")
        self.assertEqual(f["itag"], 140)

    def test_resposta_ios_sem_url_nao_serve(self):
        self.assertIsNone(innertube.escolher_formato(_resposta("ios_sem_url"), "m4a"))

    def test_signature_cipher_nao_serve(self):
        r = _resposta("ios_producer_ok")
        for f in r["streamingData"]["adaptiveFormats"]:
            f["signatureCipher"] = "s=X&url=" + urllib.parse.quote(f.pop("url"))
        self.assertIsNone(innertube.escolher_formato(r, "m4a"))

    def test_opus_sem_opus_na_resposta(self):
        # ios_producer so tem H.264/mp4a: quem pediu opus vai para o proximo cliente.
        self.assertIsNone(innertube.escolher_formato(_resposta("ios_producer_ok"), "opus"))

    def test_opus_quando_tem(self):
        r = _resposta("ios_producer_ok")
        r["streamingData"]["adaptiveFormats"].append({
            "itag": 251, "mimeType": 'audio/webm; codecs="opus"', "bitrate": 140000,
            "contentLength": "3500000", "url": "https://exemplo/251"})
        self.assertEqual(innertube.escolher_formato(r, "opus")["itag"], 251)

    def test_mp3_pega_o_melhor_audio(self):
        r = _resposta("ios_producer_ok")
        r["streamingData"]["adaptiveFormats"].append({
            "itag": 251, "mimeType": 'audio/webm; codecs="opus"', "bitrate": 160000,
            "contentLength": "3500000", "url": "https://exemplo/251"})
        self.assertEqual(innertube.escolher_formato(r, "mp3")["itag"], 251)

    def test_sem_tamanho_nao_serve(self):
        r = _resposta("ios_producer_ok")
        for f in r["streamingData"]["adaptiveFormats"]:
            f.pop("contentLength", None)
        self.assertIsNone(innertube.escolher_formato(r, "m4a"))

    def test_drc_so_se_nao_tiver_o_normal(self):
        r = _resposta("ios_producer_ok")
        drc = dict(next(f for f in r["streamingData"]["adaptiveFormats"] if f["itag"] == 140),
                   isDrc=True, bitrate=999999, url="https://exemplo/drc")
        r["streamingData"]["adaptiveFormats"].append(drc)
        self.assertFalse(innertube.escolher_formato(r, "m4a").get("isDrc"))


class TestInfo(unittest.TestCase):

    def setUp(self):
        self.resposta = _resposta("ios_producer_ok")
        self.formato = innertube.escolher_formato(self.resposta, "m4a")

    def test_metadados_que_o_download_usa(self):
        info = innertube.montar_info(self.resposta, self.formato, "com.google.ios.youtubeproducer/0.1", pot=None)

        self.assertEqual(info["id"], "CF9fH1gttaw")
        self.assertEqual(info["title"], "Resurrection Band - Midnight Son (HQ)")
        self.assertEqual(info["duration"], 203)
        self.assertEqual(info["uploader"], "Real 80s CCM")
        self.assertEqual(info["channel"], "Real 80s CCM")
        self.assertEqual(info["thumbnail"], "https://i.ytimg.com/vi/CF9fH1gttaw/maxresdefault.jpg")
        self.assertEqual(info["webpage_url"], "https://www.youtube.com/watch?v=CF9fH1gttaw")
        self.assertEqual(info["extractor_key"], "Youtube")

    def test_formato_no_jeito_do_yt_dlp(self):
        info = innertube.montar_info(self.resposta, self.formato, "UA/1", pot=None)
        (f,) = info["formats"]

        self.assertEqual(f["format_id"], "140")
        self.assertEqual(f["ext"], "m4a")
        self.assertEqual(f["acodec"], "mp4a.40.2")
        self.assertEqual(f["vcodec"], "none")
        self.assertEqual(f["container"], "m4a_dash")
        self.assertEqual(f["protocol"], "https")
        self.assertEqual(f["filesize"], int(self.formato["contentLength"]))
        self.assertEqual(f["http_headers"], {"User-Agent": "UA/1"})
        self.assertEqual(f["url"], self.formato["url"])
        # Igual ao yt-dlp: o googlevideo estrangula Range maior que 10 MiB.
        self.assertEqual(f["downloader_options"], {"http_chunk_size": 10 * 1024 * 1024})

    def test_token_gvs_vai_como_pot_na_url(self):
        f = innertube.montar_info(self.resposta, self.formato, "UA/1", pot="R1ZT+/=")["formats"][0]
        consulta = urllib.parse.parse_qs(urllib.parse.urlparse(f["url"]).query)
        self.assertEqual(consulta["pot"], ["R1ZT+/="])
        self.assertEqual(consulta["itag"], ["140"])


class TestBuscarInfo(unittest.TestCase):
    """O laco que pede cliente por cliente, com o POST trocado por respostas gravadas."""

    def _clientes(self):
        exige = _politica(True, True, not_required_with_player_token=True)
        return {
            "ios_producer": _cliente("IOS_PRODUCER", prioridade=10),
            "android_vr": _cliente("ANDROID_VR", gvs=exige, player=_politica(recommended=True), prioridade=20, web=True),
            "ios": _cliente("IOS", gvs=exige, player=_politica(recommended=True), prioridade=10, web=True),
        }

    def _clientes_de_app(self):
        exige = _politica(True, True, not_required_with_player_token=True)
        return {
            "ios_producer": _cliente("IOS_PRODUCER", prioridade=10),
            "android_vr": _cliente("ANDROID_VR", gvs=exige, player=_politica(recommended=True), prioridade=20),
            "ios": _cliente("IOS", gvs=exige, player=_politica(recommended=True), prioridade=10),
        }

    def _buscar(self, respostas, credencial=CREDENCIAL, codec="m4a", clientes=None):
        pedidos = []

        def postar(url, corpo, cabecalhos):
            nome = corpo["context"]["client"]["clientName"]
            pedidos.append((nome, corpo, cabecalhos))
            r = respostas[nome]
            if isinstance(r, Exception):
                raise r
            return copy.deepcopy(r)

        info = innertube.buscar_info("CF9fH1gttaw", credencial, clientes or self._clientes(), codec, postar=postar)
        return info, pedidos

    def test_primeiro_cliente_que_da_url(self):
        info, pedidos = self._buscar({"IOS_PRODUCER": _resposta("ios_producer_ok")})
        self.assertEqual(info["formats"][0]["format_id"], "140")
        self.assertEqual([p[0] for p in pedidos], ["IOS_PRODUCER"])
        # ios_producer nao pede token: nada de pot na URL.
        self.assertNotIn("pot=", info["formats"][0]["url"])

    def test_cai_para_o_proximo_e_poe_o_pot_de_quem_exige(self):
        r_ios = _resposta("ios_producer_ok")  # mesma forma, servida pelo cliente IOS
        info, pedidos = self._buscar({
            "IOS_PRODUCER": _resposta("android_vr_login_required"),
            "ANDROID_VR": IOError("rede caiu"),
            "IOS": r_ios,
        })
        self.assertEqual([p[0] for p in pedidos], ["IOS_PRODUCER", "ANDROID_VR", "IOS"])
        consulta = urllib.parse.parse_qs(urllib.parse.urlparse(info["formats"][0]["url"]).query)
        self.assertEqual(consulta["pot"], [CREDENCIAL["po_token_gvs"]])
        self.assertEqual(pedidos[2][1]["serviceIntegrityDimensions"]["poToken"], CREDENCIAL["po_token_player"])
        self.assertEqual(info["formats"][0]["http_headers"]["User-Agent"], "UA/1")

    def test_nenhum_cliente_serve(self):
        info, pedidos = self._buscar({
            "IOS_PRODUCER": _resposta("android_vr_login_required"),
            "ANDROID_VR": _resposta("android_vr_login_required"),
            "IOS": _resposta("ios_sem_url"),
        })
        self.assertIsNone(info)
        self.assertEqual(len(pedidos), 3)

    def test_token_de_integridade_vai_no_cliente_de_app_e_nao_vira_pot_na_url(self):
        info, pedidos = self._buscar({
            "IOS_PRODUCER": _resposta("android_vr_login_required"),
            "ANDROID_VR": _resposta("ios_producer_ok"),
        }, credencial=CREDENCIAL_ANDROID, clientes=self._clientes_de_app())

        self.assertEqual([p[0] for p in pedidos], ["IOS_PRODUCER", "ANDROID_VR"])
        self.assertEqual(pedidos[1][1]["serviceIntegrityDimensions"]["poToken"], INTEGRIDADE)
        # O GVS (WebPO) nao e usado pelo cliente de app: nada de pot= na URL.
        self.assertNotIn("pot=", info["formats"][0]["url"])

    def test_bot_check_localizado_cai_para_o_proximo_cliente(self):
        resposta = {"playabilityStatus": {
            "status": "LOGIN_REQUIRED", "reason": "Faça login para confirmar que você não é um bot"}}
        info, pedidos = self._buscar(
            {"IOS_PRODUCER": resposta, "ANDROID_VR": _resposta("ios_producer_ok")},
            credencial=CREDENCIAL_ANDROID, clientes=self._clientes_de_app())

        self.assertEqual([p[0] for p in pedidos], ["IOS_PRODUCER", "ANDROID_VR"])
        self.assertIsNotNone(info)

    def test_token_web_nao_e_mandado_para_cliente_de_app(self):
        info, pedidos = self._buscar(
            {"IOS_PRODUCER": _resposta("android_vr_login_required"),
             "ANDROID_VR": _resposta("android_vr_login_required"),
             "IOS": _resposta("ios_sem_url")},
            credencial=CREDENCIAL, clientes=self._clientes_de_app())

        self.assertIsNone(info)
        # Sem o token de integridade os clientes de app nem sao tentados.
        self.assertEqual([p[0] for p in pedidos], ["IOS_PRODUCER"])

    def test_unplayable_tenta_o_proximo(self):
        # Medido: mweb e tv_simply dao UNPLAYABLE e web_embedded ERROR num video normal, entao
        # esses status tambem sao do cliente, nao so do video.
        info, pedidos = self._buscar({
            "IOS_PRODUCER": {"playabilityStatus": {"status": "UNPLAYABLE", "reason": "x"}},
            "ANDROID_VR": _resposta("ios_producer_ok")})
        self.assertIsNotNone(info)
        self.assertEqual(len(pedidos), 2)

    def test_token_nunca_vai_inteiro_para_o_log(self):
        import io
        from contextlib import redirect_stdout
        saida = io.StringIO()
        with redirect_stdout(saida):
            self._buscar({"IOS_PRODUCER": _resposta("android_vr_login_required"),
                          "ANDROID_VR": _resposta("android_vr_login_required"),
                          "IOS": _resposta("ios_sem_url")}, credencial=CREDENCIAL_COMPLETA)
        log = saida.getvalue()
        self.assertTrue(log)
        for token in (CREDENCIAL["po_token_gvs"], CREDENCIAL["po_token_player"], INTEGRIDADE,
                      CREDENCIAL["po_token_gvs"][:7]):
            self.assertNotIn(token, log)


class TestArgumentosDoExtrator(unittest.TestCase):
    """Na volta para o yt-dlp o token vai pelo extractor_args documentado, sem forcar cliente."""

    def test_token_so_para_quem_a_politica_pede(self):
        exige = _politica(True, True, not_required_with_player_token=True)
        clientes = {
            "ios": _cliente("IOS", gvs=exige, player=_politica(recommended=True)),
            "mweb": _cliente("MWEB", js=True, gvs=_politica(True, True), player=_politica(recommended=True), web=True),
            "web": _cliente("WEB", js=True, gvs=_politica(True, True), web=True),
            "visionos": _cliente("VISIONOS"),
            "_x": _cliente("X", gvs=exige, web=True),
        }
        args = innertube.argumentos_do_extrator(CREDENCIAL_COMPLETA, clientes)["youtube"]

        self.assertEqual(args["visitor_data"], ["VISITANTE123"])
        # ios (app) recebe a integridade Android como player; os WebPO recebem o WebPO.
        # O GVS e WebPO: nunca vai para cliente de app.
        self.assertEqual(sorted(args["po_token"]), sorted([
            "ios.player+" + INTEGRIDADE + "==",
            "mweb.gvs+" + CREDENCIAL["po_token_gvs"],
            "mweb.player+" + CREDENCIAL["po_token_player"],
            "web.gvs+" + CREDENCIAL["po_token_gvs"],
        ]))
        self.assertNotIn("player_client", args)

    def test_sem_token_de_integridade_cliente_de_app_nao_recebe(self):
        exige = _politica(True, True, not_required_with_player_token=True)
        clientes = {"ios": _cliente("IOS", gvs=exige, player=_politica(recommended=True))}
        args = innertube.argumentos_do_extrator(CREDENCIAL, clientes)["youtube"]
        self.assertNotIn("po_token", args)

    def test_o_yt_dlp_instalado_aceita_o_formato(self):
        import yt_dlp
        from yt_dlp.extractor.youtube._video import YoutubeIE
        from yt_dlp.extractor.youtube._base import _PoTokenContext

        args = innertube.argumentos_do_extrator(SO_GVS, innertube.clientes_do_yt_dlp(yt_dlp))
        ie = YoutubeIE(yt_dlp.YoutubeDL({"extractor_args": args, "quiet": True}))
        self.assertEqual(ie._get_config_po_token("web", _PoTokenContext.GVS), SO_GVS["po_token_gvs"])
        self.assertEqual(ie._configuration_arg("visitor_data", casesense=True), ["VISITANTE123"])
        self.assertEqual(ie._configuration_arg("player_client"), [])
        self.assertIsNone(ie._get_config_po_token("ios", _PoTokenContext.GVS))
        self.assertIsNone(ie._get_config_po_token("android_vr", _PoTokenContext.GVS))

        # Integridade Android: vira o player token dos clientes de app no yt-dlp, com padding.
        args = innertube.argumentos_do_extrator(CREDENCIAL_ANDROID, innertube.clientes_do_yt_dlp(yt_dlp))
        ie = YoutubeIE(yt_dlp.YoutubeDL({"extractor_args": args, "quiet": True}))
        esperado = INTEGRIDADE + "=="
        for cliente in ("android", "android_vr", "ios"):
            self.assertEqual(ie._get_config_po_token(cliente, _PoTokenContext.PLAYER), esperado, cliente)
        self.assertIsNone(ie._get_config_po_token("web", _PoTokenContext.GVS))
        self.assertIsNone(ie._get_config_po_token("ios_producer", _PoTokenContext.PLAYER))
        self.assertEqual(ie._configuration_arg("player_client"), [])

    def test_log_diz_o_que_cada_cliente_mandou(self):
        self.assertEqual(innertube.resumo_dos_formatos(_resposta("ios_sem_url")),
                         "audio [139,140,251]: 0 com url, 0 com signatureCipher, 3 sem nada; sabr=sim")
        self.assertIn("2 com url", innertube.resumo_dos_formatos(_resposta("ios_producer_ok")))

    def test_sem_credencial_nada(self):
        self.assertEqual(innertube.argumentos_do_extrator(None, {}), {})


class TestCacheDeClientes(unittest.TestCase):
    """O cache do SnapTube (LruCache(50) do o.C8108ve0): lembra o cliente vencedor por video/codec."""

    def test_lembra_por_video_e_codec_e_esquece_o_mais_antigo(self):
        cache = innertube.CacheDeClientes(tamanho=2)
        cache.lembrar(("v1", "m4a"), "ios")
        cache.lembrar(("v1", "opus"), "android")
        self.assertEqual(cache.preferido(("v1", "m4a")), "ios")
        cache.lembrar(("v2", "m4a"), "web")
        self.assertIsNone(cache.preferido(("v1", "m4a")), "o mais antigo saiu")
        cache.lembrar(("v1", "opus"), "ios")
        cache.lembrar(("v3", "m4a"), "android")
        self.assertIsNone(cache.preferido(("v2", "m4a")))
        cache.limpar()
        self.assertIsNone(cache.preferido(("v1", "opus")))

    def test_preferido_vai_para_a_frente_sem_mudar_o_resto(self):
        self.assertEqual(innertube.ordenar_com_preferido(["a", "b", "c"], "c"), ["c", "a", "b"])
        self.assertEqual(innertube.ordenar_com_preferido(["a", "b"], "a"), ["a", "b"])
        self.assertEqual(innertube.ordenar_com_preferido(["a", "b"], "x"), ["a", "b"])
        self.assertEqual(innertube.ordenar_com_preferido(["a", "b"], None), ["a", "b"])

    def test_buscar_info_tenta_primeiro_o_cliente_vencedor(self):
        exige = _politica(True, True, not_required_with_player_token=True)
        clientes = {
            "ios_producer": _cliente("IOS_PRODUCER", prioridade=10),
            "ios": _cliente("IOS", gvs=exige, player=_politica(recommended=True), prioridade=10),
        }
        pedidos = []

        def postar(url, corpo, cabecalhos):
            nome = corpo["context"]["client"]["clientName"]
            pedidos.append(nome)
            if nome == "IOS_PRODUCER":
                return copy.deepcopy(_resposta("android_vr_login_required"))
            return copy.deepcopy(_resposta("ios_producer_ok"))

        cache = innertube.CacheDeClientes()
        self.assertIsNotNone(innertube.buscar_info(
            "CF9fH1gttaw", CREDENCIAL_ANDROID, clientes, "m4a", postar=postar, cache=cache))
        self.assertEqual(pedidos, ["IOS_PRODUCER", "IOS"])
        self.assertEqual(cache.preferido(("CF9fH1gttaw", "m4a")), "ios")

        pedidos.clear()
        self.assertIsNotNone(innertube.buscar_info(
            "CF9fH1gttaw", CREDENCIAL_ANDROID, clientes, "m4a", postar=postar, cache=cache))
        self.assertEqual(pedidos, ["IOS"], "o vencedor do mesmo video/codec vai na frente")

        pedidos.clear()
        self.assertIsNotNone(innertube.buscar_info(
            "CF9fH1gttaw", CREDENCIAL_ANDROID, clientes, "aac", postar=postar, cache=cache))
        self.assertEqual(pedidos, ["IOS_PRODUCER", "IOS"], "outro codec nao herda o vencedor")


def _com_anuncio(resposta, segundos=15):
    """[resposta] com um anuncio antes do video, no formato que o player manda (adPlacements)."""
    r = copy.deepcopy(resposta)
    r["adPlacements"] = [{"adPlacementRenderer": {
        "config": {"adPlacementConfig": {"kind": "AD_PLACEMENT_KIND_START"}},
        "renderer": {"instreamVideoAdRenderer": {"playerVars": f"length_seconds={segundos}&foo=1"}},
    }}]
    return r


class TestEsperaDoAnuncio(unittest.TestCase):
    """Com anuncio, o googlevideo da 403 ate o fim dele: o yt-dlp grava available_at e dorme."""

    def _buscar(self, resposta, **kw):
        clientes = {"ios_producer": _cliente("IOS_PRODUCER")}
        return innertube.buscar_info("CF9fH1gttaw", {}, clientes, "m4a",
                                     postar=lambda *a: copy.deepcopy(resposta), **kw)

    def test_prazo_do_yt_dlp_vai_no_formato(self):
        vistos = []

        def prazo(resposta, video_id, cliente):
            vistos.append((video_id, cliente, "adPlacements" in resposta))
            return 1234567890

        info = self._buscar(_com_anuncio(_resposta("ios_producer_ok")), prazo_do_anuncio=prazo)
        self.assertEqual(info["formats"][0]["available_at"], 1234567890)
        self.assertEqual(vistos, [("CF9fH1gttaw", "ios_producer", True)])

    def test_sem_como_calcular_recusa_a_resposta_com_anuncio(self):
        self.assertIsNone(self._buscar(_com_anuncio(_resposta("ios_producer_ok"))))

    def test_sem_anuncio_nao_precisa_do_prazo(self):
        info = self._buscar(_resposta("ios_producer_ok"))
        self.assertEqual(info["formats"][0]["format_id"], "140")
        self.assertFalse(info["formats"][0].get("available_at"))

    def test_prazo_que_quebra_recusa(self):
        def prazo(*a):
            raise KeyError("mudou")
        self.assertIsNone(self._buscar(_com_anuncio(_resposta("ios_producer_ok")), prazo_do_anuncio=prazo))

    def test_com_a_funcao_do_yt_dlp_instalado(self):
        try:
            import yt_dlp
        except ImportError:
            self.skipTest("yt-dlp nao instalado")
        import time
        ie = yt_dlp.YoutubeDL({"quiet": True}).get_info_extractor("Youtube")
        if not hasattr(ie, "_get_available_at_timestamp"):
            self.skipTest("yt-dlp sem _get_available_at_timestamp")
        antes = time.time()
        info = self._buscar(_com_anuncio(_resposta("ios_producer_ok"), 15),
                            prazo_do_anuncio=ie._get_available_at_timestamp)
        self.assertGreaterEqual(info["formats"][0]["available_at"], antes + 15)
        self.assertLessEqual(info["formats"][0]["available_at"], time.time() + 16)


class TestFaixaTopic(unittest.TestCase):
    """Video "Artista - Topic" (YouTube Music): a descricao auto-gerada traz faixa, artista,
    album e ano, e o yt-dlp os le de la. ios_producer_topic e a resposta real do
    3W7EpCb8Ojw (Lovedrive, Scorpions - Topic) de 24/12/2026, URLs e visitorData trocados."""

    def setUp(self):
        self.resposta = _resposta("ios_producer_topic")
        self.info = innertube.montar_info(self.resposta, innertube.escolher_formato(self.resposta, "m4a"), "UA/1", pot=None)

    def test_campos_de_musica_iguais_aos_do_yt_dlp(self):
        # yt-dlp 2026.12.12 no mesmo video: track Lovedrive, artist Scorpions, album Lovedrive, 1979.
        self.assertEqual(self.info["track"], "Lovedrive")
        self.assertEqual(self.info["artists"], ["Scorpions"])
        self.assertEqual(self.info["artist"], "Scorpions")
        self.assertEqual(self.info["album"], "Lovedrive")
        self.assertEqual(self.info["release_year"], 1979)
        self.assertEqual(self.info["release_date"], "19790101")

    def test_autor_sem_o_sufixo_topic(self):
        self.assertEqual(self.info["uploader"], "Scorpions")
        self.assertEqual(self.info["channel"], "Scorpions")

    def test_tags_que_o_download_grava(self):
        import helpers
        self.assertEqual(helpers._resolve_metadata(self.info["title"], None, None, self.info),
                         ("Lovedrive", "Scorpions", "Lovedrive"))

    def test_miniatura_maxres_como_o_yt_dlp(self):
        # A resposta so traz ate sddefault (640x480); o yt-dlp usa a maxresdefault. Em jpg: o
        # MP4Cover so guarda JPEG/PNG.
        self.assertEqual(self.info["thumbnail"], "https://i.ytimg.com/vi/3W7EpCb8Ojw/maxresdefault.jpg")
        self.assertIn("https://i.ytimg.com/vi/3W7EpCb8Ojw/sddefault.jpg", [t["url"] for t in self.info["thumbnails"]])

    def test_descricao_comum_nao_inventa_campos(self):
        info = innertube.montar_info(_resposta("ios_producer_ok"),
                                     innertube.escolher_formato(_resposta("ios_producer_ok"), "m4a"), "UA/1", pot=None)
        for campo in ("track", "artist", "artists", "album", "release_year"):
            self.assertNotIn(campo, info)

    def test_varios_artistas(self):
        texto = ("Provided to YouTube by X\n\nCancao · Fulano · Beltrano\n\nDisco\n\n℗ 2001 Selo\n\n"
                 "Released on: 2001-05-02\n\nAuto-generated by YouTube.")
        campos = innertube.campos_da_descricao(texto)
        self.assertEqual(campos["artists"], ["Fulano", "Beltrano"])
        self.assertEqual((campos["track"], campos["album"], campos["release_year"]), ("Cancao", "Disco", 2001))
        self.assertEqual(innertube.campos_da_descricao("Video comum\nsem nada"), {})
        self.assertEqual(innertube.campos_da_descricao(None), {})

    def test_mesma_expressao_do_yt_dlp_instalado(self):
        # Se o yt-dlp mudar a leitura da descricao, este teste avisa (so espacos podem diferir).
        try:
            import yt_dlp.extractor.youtube._video as video
        except ImportError:
            self.skipTest("yt-dlp nao instalado")
        import ast
        import inspect
        import re
        fonte = inspect.getsource(video)
        marca = fonte.find("Youtube Music Auto-generated description")
        if marca < 0:
            self.skipTest("yt-dlp sem a leitura da descricao auto-gerada")
        ini = fonte.index("r\'\'\'(?xs)", marca)
        fim = fonte.index("\'\'\'", ini + 4) + 3
        deles = ast.literal_eval(fonte[ini:fim])
        self.assertEqual(re.sub(r"\s+", "", deles), re.sub(r"\s+", "", innertube._DESCRICAO_AUTO_GERADA.pattern))


@unittest.skipUnless(os.environ.get("YTDOWN_NETWORK_TESTS") == "1", "rede: YTDOWN_NETWORK_TESTS=1")
class TestFaixaTopicNaRede(unittest.TestCase):

    def test_bate_com_o_yt_dlp(self):
        import yt_dlp
        info = innertube.buscar_info("3W7EpCb8Ojw", {}, innertube.clientes_do_yt_dlp(yt_dlp), "m4a")
        self.assertIsNotNone(info, "caminho rapido nao deu o Lovedrive")
        with yt_dlp.YoutubeDL({"quiet": True, "format": "140/bestaudio/best"}) as ydl:
            ref = ydl.extract_info("https://www.youtube.com/watch?v=3W7EpCb8Ojw", download=False)
        for campo in ("title", "track", "artist", "album", "release_year", "uploader", "channel"):
            self.assertEqual(info.get(campo), ref.get(campo), campo)


class TestDiagnosticoFacade(unittest.TestCase):
    """A fachada expõe o último diagnóstico do buscar_info como JSON string."""

    def test_publica_cliente_recusas_e_bot_check(self):
        import ytdown

        coleta = {
            "cliente": "ios_producer",
            "tentados": ["ios_producer", "android_vr"],
            "recusas": [{"cliente": "android_vr", "motivo": "bot check", "bot_check": True}],
            "bot_check": True,
            "bot_check_motivo": "bot check",
        }
        innertube._publicar_diagnostico(coleta)

        dados = json.loads(ytdown.diagnostico_busca())
        self.assertEqual(dados["cliente"], "ios_producer")
        self.assertEqual(len(dados["tentados"]), 2)
        self.assertEqual(len(dados["recusas"]), 1)
        self.assertTrue(dados["bot_check"])
        self.assertEqual(dados["bot_check_motivo"], "bot check")


if __name__ == "__main__":
    unittest.main()
