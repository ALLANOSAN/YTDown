"""O YouTube recusa o audio as vezes (HTTP 403) e aceita na tentativa seguinte.

Visto no aparelho (22/12/2026): 2 de 13 faixas falharam com "unable to
download video data: HTTP Error 403: Forbidden". Com ignoreerrors, o yt-dlp
devolve as informacoes do video sem ter gravado o arquivo. Pedir o video de
novo gera outro endereco do servidor e costuma funcionar.
"""
import json
import os
import shutil
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import download  # noqa: E402


class FakeYDLQueRecusa:
    """Nas primeiras [recusas] chamadas devolve o video sem gravar o arquivo."""

    recusas = 0
    chamadas = 0

    def __init__(self, opts):
        self.opts = opts

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def prepare_filename(self, info):
        return self.opts["outtmpl"].replace("%(ext)s", "m4a")

    def extract_info(self, url, download=False, **kw):
        FakeYDLQueRecusa.chamadas += 1
        info = {"id": "abc", "title": "Heart's Desire", "ext": "m4a"}
        if FakeYDLQueRecusa.chamadas > FakeYDLQueRecusa.recusas:
            with open(self.prepare_filename(info), "w") as f:
                f.write("audio")
        return info


class TestNovasTentativas(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        FakeYDLQueRecusa.chamadas = 0

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def _baixar(self, recusas):
        FakeYDLQueRecusa.recusas = recusas
        saida = os.path.join(self.tmp, "Heart's Desire.%(ext)s")
        with mock.patch.object(download, "_get_yt_dlp_module") as m_mod, \
                mock.patch.object(download, "_force_metadata_with_mutagen", return_value=True), \
                mock.patch.object(download.time, "sleep"):
            m_mod.return_value.YoutubeDL = FakeYDLQueRecusa
            return json.loads(download.download_video(
                "https://www.youtube.com/watch?v=abc", saida, format_type="audio",
                quality="128", app_files_dir=self.tmp,
            ))

    def test_recusa_uma_vez_e_baixa_na_segunda(self):
        r = self._baixar(recusas=1)
        self.assertTrue(r["success"], r)
        self.assertEqual(FakeYDLQueRecusa.chamadas, 2)

    def test_desiste_depois_de_tres_tentativas(self):
        r = self._baixar(recusas=99)
        self.assertFalse(r["success"])
        self.assertEqual(FakeYDLQueRecusa.chamadas, 3)

    def test_sem_recusa_baixa_de_primeira(self):
        r = self._baixar(recusas=0)
        self.assertTrue(r["success"], r)
        self.assertEqual(FakeYDLQueRecusa.chamadas, 1)


if __name__ == "__main__":
    unittest.main()
