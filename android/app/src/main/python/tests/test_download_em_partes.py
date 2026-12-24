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
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import download  # noqa: E402

CONTEUDO = os.urandom(1_000_003)  # tamanho que nao divide por 4


class Servidor(BaseHTTPRequestHandler):
    aceita_range = True
    pedidos = []

    def log_message(self, *a):
        pass

    def do_GET(self):
        r = self.headers.get("Range")
        Servidor.pedidos.append(r)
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
        self.wfile.write(corpo)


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


if __name__ == "__main__":
    unittest.main()
