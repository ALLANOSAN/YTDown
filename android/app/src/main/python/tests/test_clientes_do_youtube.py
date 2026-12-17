"""O app nao pode forcar o perfil de cliente do YouTube no yt-dlp.

Visto no aparelho (2026-12-17): toda busca de video falhava com "Requested
format is not available". fetch.py e availability.py forcavam
player_client=["android", "web"]; o YouTube passou a nao entregar formatos
de audio a esses perfis sem PO token. Medido com o yt-dlp 2026.12.06 e
2026.12.12, com e sem motor de JavaScript: forcado, 4 de 4 videos falham;
na escolha padrao do yt-dlp (que ele ajusta a cada versao), os 4 abrem.
"""
import json
import os
import sys
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import availability  # noqa: E402
import fetch  # noqa: E402


class _YdlQueGuardaOpcoes:
    opcoes = None

    def __init__(self, opts):
        _YdlQueGuardaOpcoes.opcoes = opts

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def extract_info(self, url, download=False, **kw):
        return {"_type": "video", "id": "x", "title": "T", "formats": []}


def _cliente_forcado(opts):
    return ((opts or {}).get("extractor_args") or {}).get("youtube", {}).get("player_client")


class TestClientesDoYouTube(unittest.TestCase):

    def test_busca_nao_forca_perfil_de_cliente(self):
        with mock.patch.object(fetch, "_get_yt_dlp_module") as m:
            m.return_value.YoutubeDL = _YdlQueGuardaOpcoes
            fetch.fetch_video_info("https://www.youtube.com/watch?v=CF9fH1gttaw", app_files_dir=None)

        self.assertIsNotNone(_YdlQueGuardaOpcoes.opcoes)
        self.assertIsNone(_cliente_forcado(_YdlQueGuardaOpcoes.opcoes))

    def test_sonda_de_disponibilidade_nao_forca_perfil_de_cliente(self):
        with mock.patch.object(availability, "_get_yt_dlp_module") as m:
            m.return_value.YoutubeDL = _YdlQueGuardaOpcoes
            availability._fabrica_padrao(None)

        self.assertIsNotNone(_YdlQueGuardaOpcoes.opcoes)
        self.assertIsNone(_cliente_forcado(_YdlQueGuardaOpcoes.opcoes))


@unittest.skipUnless(os.environ.get("YTDOWN_NETWORK_TESTS") == "1", "rede: YTDOWN_NETWORK_TESTS=1")
class TestClientesDoYouTubeNaRede(unittest.TestCase):

    def test_video_do_print_abre_na_busca(self):
        resultado = json.loads(fetch.fetch_video_info("https://youtube.com/watch?v=CF9fH1gttaw", app_files_dir=None))
        self.assertTrue(resultado.get("success"), resultado.get("error"))
        self.assertIn("Midnight Son", resultado["data"]["title"])


if __name__ == "__main__":
    unittest.main()
