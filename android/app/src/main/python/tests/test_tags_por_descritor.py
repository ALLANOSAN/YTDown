"""Ler e gravar tags pelo descritor ja aberto, sem copiar o arquivo.

Medido no aparelho: de 90 a 95% do tempo de ler/gravar uma faixa da
biblioteca (SAF) era copiar o arquivo inteiro para o cache e de volta; o
Mutagen em si gasta ~1 ms. Reabrir o arquivo SAF pelo caminho
/proc/self/fd/N da "Permission denied" (scoped storage); o descritor aberto
pelo ContentResolver funciona. Por isso a entrada e o numero do descritor.

O que estes testes garantem: pelo descritor o resultado e IDENTICO ao do
caminho — mesmas tags na leitura e os mesmos bytes no arquivo gravado,
inclusive quando o arquivo encolhe (capa grande trocada por pequena), que e
onde uma gravacao sem truncar deixaria lixo no fim.
"""
import json
import os
import shutil
import subprocess
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import metadata  # noqa: E402
from tests.apoio import pasta_temporaria  # noqa: E402

TEM_FFMPEG = shutil.which("ffmpeg") is not None


def _jpeg(tamanho):
    """JPEG valido o bastante para o Mutagen, com o tamanho pedido."""
    corpo = b"\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00"
    return corpo + b"\x00" * max(0, tamanho - len(corpo) - 2) + b"\xff\xd9"


@unittest.skipUnless(TEM_FFMPEG, "precisa de ffmpeg para criar os arquivos")
class TestTagsPorDescritor(unittest.TestCase):

    def setUp(self):
        self.dir = pasta_temporaria(self)

    def _audio(self, nome, codec):
        caminho = os.path.join(self.dir, nome)
        subprocess.run(
            ["ffmpeg", "-y", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=mono", "-t", "1",
             "-c:a", codec, "-metadata", "title=Original", "-metadata", "artist=Banda",
             "-metadata", "album=Disco", caminho],
            check=True, capture_output=True,
        )
        return caminho

    def _capa(self, nome, tamanho):
        caminho = os.path.join(self.dir, nome)
        with open(caminho, "wb") as f:
            f.write(_jpeg(tamanho))
        return caminho

    def _copia(self, origem, nome):
        destino = os.path.join(self.dir, nome)
        shutil.copyfile(origem, destino)
        return destino

    def _pelo_descritor(self, funcao, caminho, *args, modo=os.O_RDWR):
        """Chama a variante _fd com um descritor aberto aqui e fechado depois."""
        fd = os.open(caminho, modo)
        try:
            return json.loads(funcao(fd, caminho, *args))
        finally:
            os.close(fd)

    def _ler_pelo_descritor(self, caminho):
        return self._pelo_descritor(metadata.read_file_metadata_fd, caminho, modo=os.O_RDONLY)

    def _gravar_pelo_descritor(self, caminho, *args):
        return self._pelo_descritor(metadata.rewrite_file_metadata_fd, caminho, *args)

    def _bytes(self, caminho):
        with open(caminho, "rb") as f:
            return f.read()

    # ---- leitura ----

    def test_leitura_m4a_pelo_descritor_igual_ao_caminho(self):
        m4a = self._audio("a.m4a", "aac")
        metadata.rewrite_file_metadata(m4a, "Frank", "Whitecross", "Unveiled",
                                       self._capa("c.jpg", 5000), None, "1994", "1", None)

        self.assertEqual(json.loads(metadata.read_file_metadata(m4a)), self._ler_pelo_descritor(m4a))
        self.assertEqual(self._ler_pelo_descritor(m4a)["title"], "Frank")

    def test_leitura_mp3_pelo_descritor_igual_ao_caminho(self):
        mp3 = self._audio("a.mp3", "libmp3lame")
        metadata.rewrite_file_metadata(mp3, "Now!", "Scorpions", "Blackout",
                                       self._capa("c.jpg", 5000), None, "1982", "5", None)

        self.assertEqual(json.loads(metadata.read_file_metadata(mp3)), self._ler_pelo_descritor(mp3))
        self.assertTrue(self._ler_pelo_descritor(mp3)["has_artwork"])

    def test_leitura_nao_fecha_nem_move_o_descritor_de_quem_chamou(self):
        m4a = self._audio("a.m4a", "aac")
        fd = os.open(m4a, os.O_RDONLY)
        try:
            metadata.read_file_metadata_fd(fd, m4a)
            os.fstat(fd)  # ainda aberto: quem abriu (o Kotlin) e quem fecha
            self.assertEqual(os.lseek(fd, 0, os.SEEK_CUR), 0)
        finally:
            os.close(fd)

    # ---- gravacao ----

    def _gravacao_igual(self, nome, codec, capa_antes, capa_depois):
        original = self._audio(nome, codec)
        args_antes = ("Titulo", "Artista", "Album", self._capa("antes.jpg", capa_antes),
                      None, "1999", "7", "1")
        args_depois = ("Outro titulo", "Outro artista", "Outro album",
                       self._capa("depois.jpg", capa_depois), None, "2001", "3", "2")

        pelo_caminho = self._copia(original, "caminho_" + nome)
        pelo_descritor = self._copia(original, "descritor_" + nome)
        for args in (args_antes, args_depois):
            self.assertTrue(json.loads(metadata.rewrite_file_metadata(pelo_caminho, *args))["success"])
            self.assertTrue(self._gravar_pelo_descritor(pelo_descritor, *args)["success"])

        self.assertEqual(self._bytes(pelo_caminho), self._bytes(pelo_descritor))
        return pelo_descritor

    def test_gravacao_m4a_pelo_descritor_gera_os_mesmos_bytes(self):
        arquivo = self._gravacao_igual("g.m4a", "aac", 5000, 8000)
        self.assertEqual(self._ler_pelo_descritor(arquivo)["title"], "Outro titulo")

    def test_gravacao_m4a_que_encolhe_nao_deixa_lixo_no_fim(self):
        # Capa de 200 KB trocada por uma de 2 KB: o arquivo tem que diminuir.
        arquivo = self._gravacao_igual("e.m4a", "aac", 200_000, 2_000)
        self.assertLess(os.path.getsize(arquivo), 100_000)

    def test_gravacao_mp3_pelo_descritor_recusa_e_nao_toca_no_arquivo(self):
        # O Mutagen grava ID3 num arquivo aberto com outra politica de padding:
        # a tag nao encolhe e o arquivo sai diferente do gravado pelo caminho
        # (medido: 213 KB contra 12 KB). Pelo descritor o mp3 e recusado e
        # quem chama usa o caminho com copia, que segue correto.
        mp3 = self._audio("r.mp3", "libmp3lame")
        antes = self._bytes(mp3)

        resultado = self._gravar_pelo_descritor(mp3, "T", "A", "L")

        self.assertFalse(resultado["success"])
        self.assertEqual(resultado["stage"], "rewrite_file_metadata_fd")
        self.assertEqual(antes, self._bytes(mp3))

    # ---- completar artista do album ----

    def _completar_pelo_descritor(self, caminho):
        return self._pelo_descritor(metadata.completar_artista_do_album_fd, caminho)

    def _m4a_sem_artista_do_album(self, nome):
        from mutagen.mp4 import MP4
        m4a = self._audio(nome, "aac")
        audio = MP4(m4a)
        audio["\xa9ART"] = ["Scorpions"]
        audio.pop("aART", None)
        audio.save()
        return m4a

    def test_completar_artista_do_album_pelo_descritor_gera_os_mesmos_bytes(self):
        # Roda em toda faixa que o Reparar Tags pula (~650 por rodada); era
        # aqui o grosso das copias de ida e volta.
        original = self._m4a_sem_artista_do_album("aa.m4a")
        pelo_caminho = self._copia(original, "caminho_aa.m4a")
        pelo_descritor = self._copia(original, "descritor_aa.m4a")

        self.assertTrue(json.loads(metadata.completar_artista_do_album(pelo_caminho))["changed"])
        self.assertTrue(self._completar_pelo_descritor(pelo_descritor)["changed"])

        self.assertEqual(self._bytes(pelo_caminho), self._bytes(pelo_descritor))

    def test_completar_pelo_descritor_nao_toca_em_quem_ja_tem(self):
        m4a = self._m4a_sem_artista_do_album("ja.m4a")
        metadata.completar_artista_do_album(m4a)
        antes = self._bytes(m4a)

        resultado = self._completar_pelo_descritor(m4a)

        self.assertFalse(resultado["changed"])
        self.assertEqual(antes, self._bytes(m4a))

    def test_completar_pelo_descritor_recusa_mp3_sem_tocar_no_arquivo(self):
        mp3 = self._audio("r2.mp3", "libmp3lame")
        antes = self._bytes(mp3)

        resultado = self._completar_pelo_descritor(mp3)

        self.assertFalse(resultado["success"])
        self.assertEqual(antes, self._bytes(mp3))

    def test_formato_sem_gravador_nao_e_falha_fatal(self):
        # Mesmo contrato do caminho com copia: o arquivo já baixou, então o
        # formato sem gravador é "pulei as tags", não "download falhou".
        txt = os.path.join(self.dir, "x.txt")
        with open(txt, "wb") as f:
            f.write(b"nada")
        resultado = self._gravar_pelo_descritor(txt, "T", "A", "L")
        self.assertTrue(resultado["success"], resultado)
        self.assertTrue(resultado["skipped"], resultado)
        self.assertFalse(resultado["tags_injected"], resultado)
        with open(txt, "rb") as f:
            self.assertEqual(f.read(), b"nada")


if __name__ == "__main__":
    unittest.main()
