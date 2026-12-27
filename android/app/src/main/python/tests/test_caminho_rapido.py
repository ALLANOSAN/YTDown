"""download_video com credencial (PO token da WebView): pedido direto ao player, 4 conexoes
e o mesmo acabamento do yt-dlp, sem o extract_info de ~3 s.

Sem rede: o POST ao player devolve a resposta real gravada (respostas_do_player/), com a
URL apontando para um servidor local que serve um m4a DASH de verdade (ftyp=dash, como o
YouTube entrega). O arquivo final tem que sair m4a normal, como no fluxo do yt-dlp.

O teste de rede (YTDOWN_NETWORK_TESTS=1) mede o pedido direto e o download completo.
"""
import copy
import json
import os
import shutil
import subprocess
import sys
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import download  # noqa: E402
import innertube  # noqa: E402
from tests.apoio import YdlDeTeste, pasta_temporaria  # noqa: E402

PASTA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "respostas_do_player")
FFMPEG, FFPROBE = shutil.which("ffmpeg"), shutil.which("ffprobe")
CREDENCIAL = json.dumps({"visitor_data": "VISITANTE123", "po_token_gvs": "R1ZTVE9LRU4tMTIzNDU2Nzg=",
                         "po_token_player": None, "po_token_android": None})
URL = "https://www.youtube.com/watch?v=CF9fH1gttaw"


def _resposta(nome):
    with open(os.path.join(PASTA, nome + ".json"), encoding="utf-8") as f:
        return json.load(f)


class Servidor(BaseHTTPRequestHandler):
    conteudo = b""
    aceita_range = True
    pedidos = []

    def log_message(self, *a):
        pass

    def do_GET(self):
        r = self.headers.get("Range")
        Servidor.pedidos.append((self.path, r, self.headers.get("User-Agent")))
        if r and Servidor.aceita_range:
            ini, fim = (int(x) for x in r.split("=")[1].split("-"))
            corpo = Servidor.conteudo[ini:fim + 1]
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {ini}-{fim}/{len(Servidor.conteudo)}")
        else:
            corpo = Servidor.conteudo
            self.send_response(200)
        self.send_header("Content-Length", str(len(corpo)))
        self.end_headers()
        try:
            self.wfile.write(corpo)
        except (BrokenPipeError, ConnectionResetError):
            pass  # quem baixa desistiu no meio (servidor sem Range): e o que o teste quer


def _marca(caminho):
    with open(caminho, "rb") as f:
        return f.read(12)[8:12]


@unittest.skipUnless(FFMPEG and FFPROBE, "precisa de ffmpeg/ffprobe")
class TestCaminhoRapido(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        pasta = pasta_temporaria(unittest.TestCase())
        origem = os.path.join(pasta, "dash.m4a")
        # 45 s de AAC a 128k (~730 KB, passa do minimo para dividir) num MP4 fragmentado
        # com marca "dash", igual ao 140 que o YouTube manda.
        subprocess.run([FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=45",
                        "-c:a", "aac", "-b:a", "128k", "-f", "mp4",
                        "-movflags", "+frag_keyframe+empty_moov+default_base_moof", "-brand", "dash", origem],
                       check=True)
        with open(origem, "rb") as f:
            Servidor.conteudo = f.read()
        assert _marca(origem) == b"dash"
        shutil.rmtree(pasta, ignore_errors=True)
        cls.srv = ThreadingHTTPServer(("127.0.0.1", 0), Servidor)
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        cls.base = f"http://127.0.0.1:{cls.srv.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()

    def setUp(self):
        Servidor.pedidos = []
        Servidor.aceita_range = True
        innertube.CACHE_DE_CLIENTES.limpar()
        self.tmp = pasta_temporaria(self)
        self.app = os.path.join(self.tmp, "files")
        os.makedirs(self.app)
        # O app acha o ffmpeg em app_files_dir/ffmpeg quando nao ha lib nativa.
        os.symlink(FFMPEG, os.path.join(self.app, "ffmpeg"))
        os.symlink(FFPROBE, os.path.join(self.app, "ffprobe"))
        self.posts = []

    def _resposta_local(self, cliente="ios_producer_ok"):
        r = _resposta(cliente)
        for f in r.get("streamingData", {}).get("adaptiveFormats", []):
            if f.get("itag") == 140:
                f["url"] = f"{self.base}/videoplayback?itag=140&c=IOS_PRODUCER"
                f["contentLength"] = str(len(Servidor.conteudo))
        return r

    def _baixar(self, respostas, credencial=CREDENCIAL, selected_format="m4a", extrair=None):
        def postar(url, corpo, cabecalhos, contexto_ssl=None):
            nome = corpo["context"]["client"]["clientName"]
            self.posts.append((nome, corpo, cabecalhos))
            return copy.deepcopy(respostas.get(nome) or _resposta("android_vr_login_required"))

        saida = os.path.join(self.tmp, "Midnight Son.%(ext)s")
        extrair = extrair or mock.DEFAULT
        with mock.patch.object(innertube, "_postar", side_effect=postar), \
                mock.patch.object(download, "_force_metadata_with_mutagen", return_value=True) as tags, \
                mock.patch.object(download, "_extrair_e_baixar", side_effect=extrair) as fluxo_antigo:
            if extrair is mock.DEFAULT:
                fluxo_antigo.side_effect = AssertionError("nao devia cair no extract_info do yt-dlp")
            r = json.loads(download.download_video(
                URL, saida, "audio", "128", None, self.app, "Resurrection Band", None, None,
                "https://capa/x.jpg", selected_format, None, 4, credencial,
            ))
        return r, tags, fluxo_antigo

    def test_baixa_sem_extract_info_e_sai_m4a_normal(self):
        inicio = time.monotonic()
        r, tags, _ = self._baixar({"IOS_PRODUCER": self._resposta_local()})
        gasto = time.monotonic() - inicio

        self.assertTrue(r["success"], r)
        self.assertEqual(r["filename"], os.path.join(self.tmp, "Midnight Son.m4a"))
        self.assertTrue(os.path.exists(r["filename"]))
        self.assertIn(_marca(r["filename"]), (b"isom", b"M4A "), "o FixupM4a tinha que tirar o DASH")
        self.assertEqual(r["detected_title"], "Resurrection Band - Midnight Son (HQ)")
        self.assertEqual(r["detected_artist"], "Resurrection Band")
        # Um pedido ao player e 4 Range no arquivo.
        self.assertEqual([p[0] for p in self.posts], ["IOS_PRODUCER"])
        ranges = [p for p in Servidor.pedidos if p[1]]
        self.assertEqual(len(ranges), 4, Servidor.pedidos)
        self.assertEqual(len(Servidor.pedidos), 4, "o yt-dlp nao pode baixar de novo")
        # Mesmas tags do fluxo de sempre: titulo/artista resolvidos e a capa pedida.
        caminho, titulo, artista, _album, capa = tags.call_args.args
        self.assertEqual((caminho, artista, capa), (r["filename"], "Resurrection Band", "https://capa/x.jpg"))
        self.assertEqual(titulo, r["detected_title"])
        sobras = [n for n in os.listdir(self.tmp) if n != "files" and n != "Midnight Son.m4a"]
        self.assertEqual(sobras, [])
        print(f"\n[caminho rapido local] download_video completo em {gasto:.2f} s")

    def test_anuncio_espera_o_available_at_antes_das_partes(self):
        # Com anuncio de 15 s, o googlevideo da 403 ate ele acabar: espera como o yt-dlp.
        resposta = self._resposta_local()
        resposta["adPlacements"] = [{"adPlacementRenderer": {
            "config": {"adPlacementConfig": {"kind": "AD_PLACEMENT_KIND_START"}},
            "renderer": {"instreamVideoAdRenderer": {"playerVars": "length_seconds=15"}},
        }}]
        with mock.patch.object(download.time, "sleep") as dormir:
            r, _, _ = self._baixar({"IOS_PRODUCER": resposta})
        self.assertTrue(r["success"], r)
        esperas = [c.args[0] for c in dormir.call_args_list]
        self.assertTrue(any(15 <= s <= 17.5 for s in esperas), esperas)

    def test_sem_credencial_tambem_vai_pelo_caminho_rapido(self):
        # ios_producer da o 140 sem token nenhum; qualquer recusa cai no yt-dlp.
        r, _, _ = self._baixar({"IOS_PRODUCER": self._resposta_local()}, credencial=None)

        self.assertTrue(r["success"], r)
        self.assertEqual([p[0] for p in self.posts], ["IOS_PRODUCER"])
        self.assertNotIn("serviceIntegrityDimensions", self.posts[0][1])
        self.assertNotIn("X-Goog-Visitor-Id", self.posts[0][2])

    def test_audio_identico_ao_baixado(self):
        r, _, _ = self._baixar({"IOS_PRODUCER": self._resposta_local()})
        sonda = json.loads(subprocess.run(
            [FFPROBE, "-v", "error", "-show_streams", "-show_format", "-of", "json", r["filename"]],
            capture_output=True, text=True, check=True).stdout)
        self.assertEqual(sonda["streams"][0]["codec_name"], "aac")
        self.assertAlmostEqual(float(sonda["format"]["duration"]), 45, delta=0.5)

    def test_mp3_converte_pelo_pos_processador_do_yt_dlp(self):
        r, _, _ = self._baixar({"IOS_PRODUCER": self._resposta_local()}, selected_format="mp3")

        self.assertTrue(r["success"], r)
        self.assertEqual(r["filename"], os.path.join(self.tmp, "Midnight Son.mp3"))
        sonda = json.loads(subprocess.run(
            [FFPROBE, "-v", "error", "-show_streams", "-of", "json", r["filename"]],
            capture_output=True, text=True, check=True).stdout)
        self.assertEqual(sonda["streams"][0]["codec_name"], "mp3")
        self.assertFalse(os.path.exists(os.path.join(self.tmp, "Midnight Son.m4a")), "o yt-dlp apaga a origem")

    def test_login_required_em_todos_cai_no_yt_dlp_com_o_token(self):
        vistos = {}

        def fluxo_antigo(ydl, url, partes, ao_progredir, ca_cert=None):
            vistos["args"] = ydl.params.get("extractor_args")
            info = {"id": "CF9fH1gttaw", "title": "Midnight Son", "ext": "m4a"}
            with open(os.path.join(self.tmp, "Midnight Son.m4a"), "wb") as f:
                f.write(b"audio")
            return info

        r, _, chamado = self._baixar({}, extrair=fluxo_antigo)

        self.assertTrue(r["success"], r)
        self.assertEqual(chamado.call_count, 1)
        self.assertGreaterEqual(len(self.posts), 2, "tinha que tentar os clientes do caminho rapido")
        args = vistos["args"]["youtube"]
        self.assertEqual(args["visitor_data"], ["VISITANTE123"])
        # Token WebPO so para os clientes web (WEBPO_CLIENTS), nunca para os de app.
        self.assertIn("web.gvs+R1ZTVE9LRU4tMTIzNDU2Nzg=", args["po_token"])
        self.assertFalse([t for t in args["po_token"] if t.startswith(("ios", "android"))], args["po_token"])
        self.assertNotIn("player_client", args)

    def test_fallback_leva_o_token_de_integridade_para_os_clientes_de_app(self):
        integridade = "QU5EUk9JRC1UT0tFTg"
        credencial = json.dumps({"visitor_data": "VISITANTE123", "po_token_gvs": None,
                                 "po_token_player": None, "po_token_android": integridade})
        vistos = {}

        def fluxo_antigo(ydl, url, partes, ao_progredir, ca_cert=None):
            vistos["args"] = ydl.params.get("extractor_args")
            with open(os.path.join(self.tmp, "Midnight Son.m4a"), "wb") as f:
                f.write(b"audio")
            return {"id": "CF9fH1gttaw", "title": "Midnight Son", "ext": "m4a"}

        r, _, chamado = self._baixar({}, credencial=credencial, extrair=fluxo_antigo)

        self.assertTrue(r["success"], r)
        self.assertEqual(chamado.call_count, 1)
        # Os clientes de app foram tentados com a integridade Android no serviceIntegrityDimensions.
        corpo_android = next(c for n, c, _ in self.posts if n == "ANDROID")
        self.assertEqual(corpo_android["serviceIntegrityDimensions"], {"poToken": integridade})
        # E a volta ao yt-dlp leva o token como player desses clientes, com o padding do yt-dlp.
        args = vistos["args"]["youtube"]
        self.assertIn("ios.player+" + integridade + "==", args["po_token"])
        self.assertIn("android.player+" + integridade + "==", args["po_token"])
        self.assertIn("android_vr.player+" + integridade + "==", args["po_token"])
        self.assertFalse([t for t in args["po_token"] if ".gvs+" in t], args["po_token"])
        self.assertNotIn("player_client", args)

    def test_servidor_sem_range_cai_no_yt_dlp(self):
        Servidor.aceita_range = False

        def fluxo_antigo(ydl, url, partes, ao_progredir, ca_cert=None):
            with open(os.path.join(self.tmp, "Midnight Son.m4a"), "wb") as f:
                f.write(b"audio")
            return {"id": "CF9fH1gttaw", "title": "Midnight Son", "ext": "m4a"}

        r, _, chamado = self._baixar({"IOS_PRODUCER": self._resposta_local()}, extrair=fluxo_antigo)

        self.assertTrue(r["success"], r)
        self.assertEqual(chamado.call_count, 1)

    def test_resposta_ios_sem_url_cai_no_yt_dlp(self):
        def fluxo_antigo(ydl, url, partes, ao_progredir, ca_cert=None):
            with open(os.path.join(self.tmp, "Midnight Son.m4a"), "wb") as f:
                f.write(b"audio")
            return {"id": "CF9fH1gttaw", "title": "Midnight Son", "ext": "m4a"}

        r, _, chamado = self._baixar({n: _resposta("ios_sem_url") for n in ("IOS_PRODUCER", "IOS", "ANDROID")},
                                     extrair=fluxo_antigo)
        self.assertTrue(r["success"], r)
        self.assertEqual(chamado.call_count, 1)


class _YdlQueGuarda(YdlDeTeste):
    opts = None

    def __init__(self, opts):
        _YdlQueGuarda.opts = opts

    def prepare_filename(self, info):
        return self.opts["outtmpl"].replace("%(ext)s", "m4a")

    def extract_info(self, url, download=False, **kw):
        with open(self.prepare_filename({}), "w") as f:
            f.write("audio")
        return {"id": "abc", "title": "T", "ext": "m4a"}


class TestSemCredencial(unittest.TestCase):
    """Sem credencial (ou com uma quebrada) o yt-dlp nao recebe extractor_args."""

    def _baixar(self, credencial_json):
        tmp = pasta_temporaria(self)
        with mock.patch.object(download, "_get_yt_dlp_module") as m_mod, \
                mock.patch.object(download, "_force_metadata_with_mutagen", return_value=True), \
                mock.patch.object(innertube, "_postar", side_effect=AssertionError("sem ffmpeg nao ha caminho rapido")):
            m_mod.return_value.YoutubeDL = _YdlQueGuarda
            return json.loads(download.download_video(
                URL, os.path.join(tmp, "x.%(ext)s"), format_type="audio", quality="128",
                app_files_dir=tmp, credencial_json=credencial_json))

    def test_sem_credencial(self):
        r = self._baixar(None)
        self.assertTrue(r["success"], r)
        # Sem token para o yt-dlp; o extractor_args so liga o motor de JS da WebView.
        self.assertNotIn("youtube", _YdlQueGuarda.opts.get("extractor_args", {}))

    def test_credencial_quebrada(self):
        r = self._baixar("{nao e json")
        self.assertTrue(r["success"], r)
        # Sem token para o yt-dlp; o extractor_args so liga o motor de JS da WebView.
        self.assertNotIn("youtube", _YdlQueGuarda.opts.get("extractor_args", {}))

    def test_parametro_logo_depois_de_partes(self):
        import inspect
        nomes = list(inspect.signature(download.download_video).parameters)
        self.assertEqual(nomes[nomes.index("partes") + 1], "credencial_json")


@unittest.skipUnless(os.environ.get("YTDOWN_NETWORK_TESTS") == "1", "rede: YTDOWN_NETWORK_TESTS=1")
@unittest.skipUnless(FFMPEG and FFPROBE, "precisa de ffmpeg/ffprobe")
class TestCaminhoRapidoNaRede(unittest.TestCase):

    def setUp(self):
        self.tmp = pasta_temporaria(self)
        self.app = os.path.join(self.tmp, "files")
        os.makedirs(self.app)
        os.symlink(FFMPEG, os.path.join(self.app, "ffmpeg"))
        os.symlink(FFPROBE, os.path.join(self.app, "ffprobe"))

    def test_sem_token_os_clientes_que_exigem_nao_dao_url(self):
        # Sem PO token, os clientes que o exigem respondem rapido e sem URL: o caminho
        # rapido devolve None nesse trecho e nao atrasa a volta para o yt-dlp.
        import yt_dlp
        clientes = innertube.clientes_do_yt_dlp(yt_dlp)
        # So os clientes de app; token invalido so para forcar o pedido e medir a resposta.
        de_app = {n: c for n, c in clientes.items() if n in ("android", "android_vr", "ios")}
        credencial_falsa = {"visitor_data": None, "po_token_gvs": None, "po_token_player": None,
                            "po_token_android": "nao-vale"}
        inicio = time.monotonic()
        info = innertube.buscar_info("CF9fH1gttaw", credencial_falsa, de_app, "m4a")
        gasto = time.monotonic() - inicio
        print(f"\n[rede] 3 clientes que exigem token, sem token valido: {gasto:.2f} s -> {info and 'info'}")
        self.assertLess(gasto, 3)

    def _baixar(self, credencial):
        saida = os.path.join(self.tmp, "faixa.%(ext)s")
        inicio = time.monotonic()
        r = json.loads(download.download_video(
            URL, saida, "audio", "128", None, self.app, None, None, None, None, "m4a", None, 4, credencial))
        return r, time.monotonic() - inicio

    def test_caminho_rapido_sem_credencial(self):
        with mock.patch.object(download, "_extrair_e_baixar", side_effect=AssertionError("caiu no yt-dlp")):
            r, gasto = self._baixar(None)
        print(f"\n[rede] download_video pelo caminho rapido sem credencial: {gasto:.2f} s")
        self.assertTrue(r["success"], r)
        self.assertNotEqual(_marca(r["filename"]), b"dash")

    def test_caminho_rapido_de_verdade(self):
        # ios_producer da o 140 com URL direta sem token (medido 24/12/2026): com qualquer
        # credencial o caminho rapido baixa sem o extract_info.
        credencial = json.dumps({"visitor_data": None, "po_token_gvs": "AAAA", "po_token_player": None})
        with mock.patch.object(download, "_extrair_e_baixar", side_effect=AssertionError("caiu no yt-dlp")):
            r, gasto = self._baixar(credencial)
        print(f"\n[rede] download_video pelo caminho rapido: {gasto:.2f} s")
        self.assertTrue(r["success"], r)
        self.assertNotEqual(_marca(r["filename"]), b"dash")

    def test_sem_cliente_que_sirva_cai_no_yt_dlp(self):
        # So os clientes que exigem token, e o token e lixo: None rapido e o yt-dlp baixa.
        import yt_dlp
        so_com_token = {n: c for n, c in innertube.clientes_do_yt_dlp(yt_dlp).items()
                        if n in ("android", "android_vr", "ios", "web", "visionos", "tv_samsung")}
        credencial = json.dumps({"visitor_data": None, "po_token_gvs": "AAAA", "po_token_player": None})
        original = innertube.buscar_info
        tempos = []

        def medir(*a, **kw):
            inicio = time.monotonic()
            try:
                return original(*a, **kw)
            finally:
                tempos.append(time.monotonic() - inicio)

        with mock.patch.object(innertube, "clientes_do_yt_dlp", return_value=so_com_token), \
                mock.patch.object(innertube, "buscar_info", side_effect=medir):
            r, gasto = self._baixar(credencial)
        print(f"\n[rede] caminho rapido sem cliente valido: {tempos[0]:.2f} s; download pelo yt-dlp: {gasto:.2f} s")
        self.assertTrue(r["success"], r)
        self.assertNotEqual(_marca(r["filename"]), b"dash")

    def test_download_sem_credencial_para_comparar(self):
        # Sem credencial o caminho rapido tambem vale; desligado aqui para medir so o yt-dlp.
        with mock.patch.object(download, "_baixar_pelo_caminho_rapido", return_value=None):
            r, gasto = self._baixar(None)
        print(f"\n[rede] download_video so pelo yt-dlp: {gasto:.2f} s")
        self.assertTrue(r["success"], r)


if __name__ == "__main__":
    unittest.main()
