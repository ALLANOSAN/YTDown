"""O QuickJS embutido (libqjs_exe.so) como motor de JavaScript do yt-dlp.

24/12/2026, no aparelho: com os cookies da conta o bot-check sumiu, mas o yt-dlp logado usa o
cliente tv, cujo endereco vem cifrado ("Signature solving failed", "n challenge solving failed")
e sem motor de JS terminava em "Requested format is not available".
"""
import os
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import download  # noqa: E402


class TestMotorDeJs(unittest.TestCase):

    def setUp(self):
        self.pasta = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.pasta, True)

    def test_com_o_quickjs_embutido_o_yt_dlp_usa_ele(self):
        caminho = os.path.join(self.pasta, "libqjs_exe.so")
        open(caminho, "wb").close()
        opcoes = {}
        download._motor_de_js(opcoes, self.pasta)
        self.assertEqual(opcoes["js_runtimes"], {"quickjs": {"path": caminho}})
        self.assertIn("ejs:github", opcoes["remote_components"])

    def test_sem_o_binario_nao_poe_o_quickjs(self):
        # So o QuickJS fica de fora: a WebView (motor_js.py) ainda pode resolver.
        for pasta in (self.pasta, None):
            opcoes = {}
            download._motor_de_js(opcoes, pasta)
            self.assertNotIn("js_runtimes", opcoes)

    def test_o_yt_dlp_aceita_a_opcao(self):
        import yt_dlp
        caminho = shutil.which("qjs")
        if not caminho:
            self.skipTest("qjs nao instalado no computador")
        with yt_dlp.YoutubeDL({"quiet": True, "js_runtimes": {"quickjs": {"path": caminho}}}) as ydl:
            self.assertIn("quickjs", ydl.params["js_runtimes"])


class TestPastaDeCache(unittest.TestCase):
    """24/12/2026, no aparelho: HOME e "/", o yt-dlp tentava gravar o cache em /.cache, nao podia
    e desistia calado. Sem cache, o QuickJS resolvia o desafio do zero em toda musica (~17,5 s)."""

    def test_cache_na_pasta_do_app(self):
        pasta = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, pasta, True)
        opcoes = {}
        download._pasta_de_cache(opcoes, pasta)
        self.assertEqual(opcoes["cachedir"], os.path.join(pasta, "cache_do_yt_dlp"))

    def test_sem_pasta_do_app_nao_mexe(self):
        opcoes = {}
        download._pasta_de_cache(opcoes, None)
        self.assertEqual(opcoes, {})

if __name__ == "__main__":
    unittest.main()
