"""Baixar um arquivo em 4 conexoes ao mesmo tempo, como o SnapTube.

No codigo do SnapTube (24/12/2026): download_threads_per_task = 4 com o "download
em varias conexoes" ligado. O YouTube limita a velocidade por conexao; o yt-dlp
baixa arquivo comum numa conexao so.
"""
import os
import shutil
import sys
import tempfile
import threading
import time
import unittest
from unittest import mock
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import download  # noqa: E402

CONTEUDO = os.urandom(1_000_003)  # tamanho que nao divide por 4


class Servidor(BaseHTTPRequestHandler):
    aceita_range = True
    pedidos = []
    # Range que devolve 403 (inicio da faixa), e atraso por pedido para as outras conexoes
    # ainda estarem baixando quando ele falha.
    falha_em = None
    atraso = 0
    abertas = 0
    max_abertas = 0
    trava = threading.Lock()

    def log_message(self, *a):
        pass

    def do_GET(self):
        with Servidor.trava:
            Servidor.abertas += 1
            Servidor.max_abertas = max(Servidor.max_abertas, Servidor.abertas)
        try:
            self._responder()
        finally:
            with Servidor.trava:
                Servidor.abertas -= 1

    def _responder(self):
        r = self.headers.get("Range")
        Servidor.pedidos.append(r)
        if r and Servidor.falha_em is not None and int(r.split("=")[1].split("-")[0]) == Servidor.falha_em:
            self.send_response(403)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        time.sleep(Servidor.atraso)
        if r and Servidor.aceita_range:
            ini, fim = (int(x) for x in r.split("=")[1].split("-"))
            corpo = CONTEUDO[ini:fim + 1]
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {ini}-{fim}/{len(CONTEUDO)}")
        else:
            corpo = CONTEUDO
            self.send_response(200)
        self.send_header("Content-Length", str(len(corpo)))
        self.end_headers()
        try:
            self.wfile.write(corpo)
        except (BrokenPipeError, ConnectionResetError):
            pass  # quem baixa desistiu no meio: e o que o teste de desistencia quer


class TestDownloadEmPartes(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        cls.srv = ThreadingHTTPServer(("127.0.0.1", 0), Servidor)
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        cls.url = f"http://127.0.0.1:{cls.srv.server_address[1]}/audio.m4a"

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()

    def setUp(self):
        Servidor.pedidos = []
        Servidor.aceita_range = True
        Servidor.falha_em = None
        Servidor.atraso = 0
        Servidor.max_abertas = 0
        self.pasta = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.pasta, True)
        self.destino = os.path.join(self.pasta, "faixa.m4a")

    def test_junta_as_4_partes_no_arquivo_identico(self):
        ok = download._baixar_em_partes(self.url, {}, len(CONTEUDO), self.destino, partes=4)

        self.assertTrue(ok)
        with open(self.destino, "rb") as f:
            self.assertEqual(f.read(), CONTEUDO)
        self.assertEqual(len(Servidor.pedidos), 4)
        self.assertTrue(all(p and p.startswith("bytes=") for p in Servidor.pedidos))

    def test_progresso_chega_a_100(self):
        vistos = []
        download._baixar_em_partes(self.url, {}, len(CONTEUDO), self.destino, partes=4, ao_progredir=vistos.append)

        self.assertEqual(vistos[-1], 100)
        self.assertEqual(vistos, sorted(vistos))

    def test_servidor_sem_range_desiste_sem_deixar_arquivo(self):
        Servidor.aceita_range = False

        ok = download._baixar_em_partes(self.url, {}, len(CONTEUDO), self.destino, partes=4)

        self.assertFalse(ok)
        self.assertFalse(os.path.exists(self.destino))

    def _tamanhos_pedidos(self):
        return [int(p.split("=")[1].split("-")[1]) - int(p.split("=")[1].split("-")[0]) + 1 for p in Servidor.pedidos]

    def test_nenhum_pedido_passa_do_teto(self):
        # O googlevideo estrangula Range maior que 10 MB (medido: 10 MB em 0,2 s; 25 MB a ~34 KB/s).
        # O yt-dlp usa http_chunk_size = 10 MiB; aqui o teto e menor so para caber no teste.
        ok = download._baixar_em_partes(self.url, {}, len(CONTEUDO), self.destino, partes=4, teto=100_000)

        self.assertTrue(ok)
        with open(self.destino, "rb") as f:
            self.assertEqual(f.read(), CONTEUDO)
        tamanhos = self._tamanhos_pedidos()
        self.assertEqual(len(tamanhos), 11)  # ceil(1_000_003 / 100_000)
        self.assertLessEqual(max(tamanhos), 100_000)
        self.assertEqual(sum(tamanhos), len(CONTEUDO))
        self.assertLessEqual(Servidor.max_abertas, 4, "no maximo 4 conexoes ao mesmo tempo")

    def test_teto_padrao_e_o_do_yt_dlp(self):
        self.assertEqual(download._TETO_POR_PEDIDO, 10 * 1024 * 1024)
        base = {"protocol": "https", "url": "u", "filesize": 50_000_000}
        self.assertEqual(download._alvo_em_partes(base)["teto"], 10 * 1024 * 1024)
        self.assertEqual(download._alvo_em_partes({**base, "downloader_options": {"http_chunk_size": 5_000_000}})["teto"],
                         5_000_000)

    def test_faixas_nunca_passam_do_teto(self):
        faixas = download._faixas(45_000_001, 4, 10 * 1024 * 1024)
        self.assertEqual(faixas[0][0], 0)
        self.assertEqual(faixas[-1][1], 45_000_000)
        self.assertTrue(all(b[0] == a[1] + 1 for a, b in zip(faixas, faixas[1:])), "sem buraco nem sobreposicao")
        self.assertLessEqual(max(fim - ini + 1 for ini, fim in faixas), 10 * 1024 * 1024)
        # Arquivo pequeno: 4 faixas iguais, como antes.
        self.assertEqual(len(download._faixas(1_000_003, 4, 10 * 1024 * 1024)), 4)

    def test_uma_parte_falhou_as_outras_param(self):
        # Antes as outras conexoes baixavam ate o fim antes do fallback para o yt-dlp.
        Servidor.falha_em = 0
        Servidor.atraso = 0.2
        inicio = time.monotonic()
        ok = download._baixar_em_partes(self.url, {}, len(CONTEUDO), self.destino, partes=4, teto=50_000)
        gasto = time.monotonic() - inicio

        self.assertFalse(ok)
        self.assertFalse(os.path.exists(self.destino))
        # 21 faixas; com o sinal compartilhado so as ja abertas terminam.
        self.assertLessEqual(len(Servidor.pedidos), 8, Servidor.pedidos)
        self.assertLess(gasto, 1.5)

    def test_formato_que_nao_da_para_dividir(self):
        self.assertIsNone(download._alvo_em_partes({"protocol": "m3u8_native", "url": "x", "filesize": 5_000_000}))
        self.assertIsNone(download._alvo_em_partes({"protocol": "https", "url": "x"}))  # sem tamanho
        self.assertIsNone(download._alvo_em_partes({"protocol": "https", "url": "x", "filesize": 100}))  # pequeno
        self.assertIsNone(download._alvo_em_partes({"protocol": "https", "url": "x", "filesize": 5_000_000,
                                                    "requested_formats": [{}, {}]}))  # video + audio
        alvo = download._alvo_em_partes({"protocol": "https", "url": "u", "filesize": 5_000_000, "http_headers": {"A": "b"},
                                         "available_at": 1700000000})
        self.assertEqual(alvo["url"], "u")
        self.assertEqual(alvo["cabecalhos"], {"A": "b"})
        self.assertEqual(alvo["tamanho"], 5_000_000)
        self.assertEqual(alvo["disponivel_em"], 1700000000)

    def test_disponivel_em_e_o_maior_dos_formatos(self):
        self.assertEqual(download._disponivel_em({"requested_formats": [{"available_at": 5}, {"available_at": 9}, {}]}), 9)
        self.assertEqual(download._disponivel_em({"available_at": 7}), 7)
        self.assertIsNone(download._disponivel_em({}))

    def test_espera_o_anuncio_antes_das_partes(self):
        # Com anuncio, o googlevideo devolve 403 ate o available_at (o yt-dlp dorme antes).
        sonos = []
        ok = download._baixar_em_partes(self.url, {}, len(CONTEUDO), self.destino, partes=4,
                                        disponivel_em=1000, relogio=lambda: 995.5, dormir=sonos.append)
        self.assertTrue(ok)
        self.assertEqual(sonos, [4.5 + 1])

    def test_sem_espera_quando_ja_passou(self):
        sonos = []
        download._baixar_em_partes(self.url, {}, len(CONTEUDO), self.destino, partes=4,
                                   disponivel_em=1000, relogio=lambda: 1000.2, dormir=sonos.append)
        download._baixar_em_partes(self.url, {}, len(CONTEUDO), self.destino, partes=4,
                                   disponivel_em=None, relogio=lambda: 1000.2, dormir=sonos.append)
        self.assertEqual(sonos, [])


class TestFixupDepoisDaAtualizacao(unittest.TestCase):
    """Uma atualizacao do yt-dlp no meio de um download limpa o sys.modules; o FixupM4a tem que
    usar o pacote que o ydl ja tem, nao o sys.modules (antes: KeyError e arquivo apagado)."""

    def test_usa_o_modulo_recebido(self):
        chamadas = []

        class Fixup:
            def __init__(self, ydl):
                pass

            def run(self, info):
                chamadas.append(info["filepath"])

        from types import SimpleNamespace
        modulo = SimpleNamespace(postprocessor=SimpleNamespace(FFmpegFixupM4aPP=Fixup))
        pasta = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, pasta, True)
        destino = os.path.join(pasta, "a.m4a")
        open(destino, "wb").close()
        with mock.patch.dict(sys.modules):
            for nome in [m for m in sys.modules if m == "yt_dlp" or m.startswith("yt_dlp.")]:
                del sys.modules[nome]
            download._corrigir_m4a_dash(object(), {"container": "m4a_dash"}, destino, modulo=modulo)
        self.assertEqual(chamadas, [destino])
        self.assertTrue(os.path.exists(destino))

    def test_sem_modulo_acha_pelo_proprio_ydl(self):
        try:
            import yt_dlp
        except ImportError:
            self.skipTest("yt-dlp nao instalado")
        ydl = yt_dlp.YoutubeDL({"quiet": True})
        with mock.patch.dict(sys.modules):
            for nome in [m for m in sys.modules if m == "yt_dlp" or m.startswith("yt_dlp.")]:
                del sys.modules[nome]
            classe = download._pos_processador_m4a(ydl, None)
        self.assertEqual(classe.__name__, "FFmpegFixupM4aPP")


if __name__ == "__main__":
    unittest.main()
