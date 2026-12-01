"""O fetch nao pode disfarcar o canal de artista nem inventar album.

Visto no aparelho: 38 faixas do Fruto Sagrado gravadas como "David
Carvalho", dono do canal. `info.get("artist") or info.get("uploader")`
mandava o canal no campo `artist`, e o Kotlin nao tinha como saber que nao
era o artista de verdade. O album caia em "YTDown" quando faltava, e com
isso o AlbumDaPlaylist do Kotlin nunca era consultado.
"""
import json
import os
import sys
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import fetch

URL = "https://www.youtube.com/watch?v=abc123"


def _video_de_fa():
    return {
        "_type": "video",
        "id": "abc123",
        "title": "Fruto Sagrado - O Impossivel",
        "uploader": "David Carvalho",
        "duration": 200,
        "formats": [{"format_id": "140", "ext": "m4a"}],
    }


class FakeYDL:
    info = None

    def __init__(self, opts):
        pass

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def extract_info(self, url, download=False, **kw):
        return FakeYDL.info


class TestCamposDeMusica(unittest.TestCase):
    def _fetch(self, info):
        FakeYDL.info = info
        with mock.patch.object(fetch, "_get_yt_dlp_module") as m_mod:
            m_mod.return_value.YoutubeDL = FakeYDL
            return json.loads(fetch.fetch_video_info(URL, app_files_dir=None))["data"]

    def test_canal_nao_vai_no_campo_artist(self):
        data = self._fetch(_video_de_fa())
        self.assertEqual(data["artist"], "")
        self.assertEqual(data["uploader"], "David Carvalho")

    def test_artist_do_youtube_music_continua_passando(self):
        info = dict(_video_de_fa(), artist="Fruto Sagrado", album="O Segredo")
        data = self._fetch(info)
        self.assertEqual(data["artist"], "Fruto Sagrado")
        self.assertEqual(data["album"], "O Segredo")

    def test_sem_album_nao_inventa_YTDown(self):
        data = self._fetch(_video_de_fa())
        self.assertEqual(data["album"], "")

    def test_none_do_yt_dlp_vira_texto_vazio_e_nao_null(self):
        # json null vira o texto "null" no org.json do Android
        info = dict(_video_de_fa(), artist=None, album=None, uploader=None, channel="Canal")
        data = self._fetch(info)
        self.assertEqual(data["artist"], "")
        self.assertEqual(data["album"], "")
        self.assertEqual(data["uploader"], "Canal")


if __name__ == "__main__":
    unittest.main()
