"""Artista do album (MP4 aART / ID3 TPE2) nas tags do arquivo.

Visto no aparelho: 275 faixas com album_artist vazio no MediaStore. Os
arquivos tinham ©ART certo e aART gravado vazio por um gravador antigo, e
nada no app reescreve um arquivo cujo album ja esta certo. Player que agrupa
por artista do album mostra o disco partido ou em "Desconhecido".

O escritor atual tambem apagava o que existia: `str(artist)` gravava o texto
"None" quando o artista vinha nulo e, com artista vazio, zerava ©ART e aART.
"""
import json
import os
import shutil
import tempfile
import unittest

from mutagen.id3 import ID3, TIT2, TPE1, TPE2
from mutagen.mp4 import MP4

from metadata import completar_artista_do_album, rewrite_file_metadata
from tests.test_artwork_roundtrip import M4A_SILENCIOSO


class TestArtistaDoAlbumM4A(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.audio = os.path.join(self.dir, "faixa.m4a")
        with open(self.audio, "wb") as f:
            f.write(M4A_SILENCIOSO)

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def _gravar(self, **tags):
        audio = MP4(self.audio)
        for chave, valor in tags.items():
            audio[chave] = valor
        audio.save()

    def test_completa_aART_vazio_com_o_artista_da_faixa(self):
        self._gravar(**{"\xa9ART": ["Oficina G3"], "\xa9nam": ["Mais alto"], "aART": [""]})

        payload = json.loads(completar_artista_do_album(self.audio))

        self.assertTrue(payload["success"], payload)
        self.assertTrue(payload["changed"])
        audio = MP4(self.audio)
        self.assertEqual(audio["aART"], ["Oficina G3"])
        self.assertEqual(audio["\xa9nam"], ["Mais alto"], "o resto das tags nao pode mudar")

    def test_aART_preenchido_nao_e_tocado(self):
        self._gravar(**{"\xa9ART": ["Klaus Meine"], "aART": ["Scorpions"]})

        payload = json.loads(completar_artista_do_album(self.audio))

        self.assertFalse(payload["changed"])
        self.assertEqual(MP4(self.audio)["aART"], ["Scorpions"])

    def test_sem_artista_da_faixa_nao_inventa(self):
        self._gravar(**{"\xa9nam": ["Sem artista"]})

        payload = json.loads(completar_artista_do_album(self.audio))

        self.assertFalse(payload["changed"])
        self.assertNotIn("aART", MP4(self.audio))

    def test_completa_ano_e_faixa_vazios(self):
        # "Let Me Fight": album certo, reparo pulava, ficava sem ano e numero.
        self._gravar(**{"\xa9ART": ["Leviticus"], "aART": ["Leviticus"], "\xa9alb": ["I Shall Conquer"]})

        payload = json.loads(completar_artista_do_album(self.audio, year="1984", track_number="3"))

        self.assertTrue(payload["changed"], payload)
        audio = MP4(self.audio)
        self.assertEqual(audio["\xa9day"], ["1984"])
        self.assertEqual(audio["trkn"][0][0], 3)
        self.assertEqual(audio["\xa9alb"], ["I Shall Conquer"])

    def test_ano_e_faixa_existentes_nao_sao_sobrescritos(self):
        self._gravar(**{"\xa9ART": ["Leviticus"], "aART": ["Leviticus"], "\xa9day": ["2000"], "trkn": [(5, 0)]})

        payload = json.loads(completar_artista_do_album(self.audio, year="1984", track_number="3"))

        self.assertFalse(payload["changed"])
        audio = MP4(self.audio)
        self.assertEqual(audio["\xa9day"], ["2000"])
        self.assertEqual(audio["trkn"][0][0], 5)

    def test_rewrite_com_artista_vazio_preserva_o_artista_que_existia(self):
        self._gravar(**{"\xa9ART": ["Petra"], "aART": ["Petra"]})

        rewrite_file_metadata(self.audio, "Creed", "", "Beyond Belief")

        audio = MP4(self.audio)
        self.assertEqual(audio["\xa9ART"], ["Petra"])
        self.assertEqual(audio["aART"], ["Petra"])

    def test_rewrite_com_artista_nulo_nao_grava_o_texto_None(self):
        rewrite_file_metadata(self.audio, "Creed", None, "Beyond Belief")

        audio = MP4(self.audio)
        self.assertNotIn(["None"], [audio.get("\xa9ART"), audio.get("aART")])


class TestArtistaDoAlbumMP3(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.audio = os.path.join(self.dir, "faixa.mp3")
        tags = ID3()
        tags.add(TIT2(encoding=3, text="Mais alto"))
        tags.add(TPE1(encoding=3, text="Oficina G3"))
        tags.add(TPE2(encoding=3, text=""))
        tags.save(self.audio, v2_version=3)

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def test_completa_TPE2_vazio_com_o_artista_da_faixa(self):
        payload = json.loads(completar_artista_do_album(self.audio))

        self.assertTrue(payload["changed"])
        tags = ID3(self.audio)
        self.assertEqual(str(tags["TPE2"]), "Oficina G3")
        self.assertEqual(str(tags["TIT2"]), "Mais alto")


if __name__ == "__main__":
    unittest.main()
