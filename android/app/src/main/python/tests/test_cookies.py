"""Testes para suporte a cookies do YouTube (cookies.txt) no yt-dlp.

RED→GREEN: quando o usuário importa cookies.txt (conta logada), o yt-dlp
consegue baixar vídeos que o YouTube esconde de acesso anônimo
(ex: "Video unavailable" em playlists gospel).

O yt-dlp suporta a opcao nativa `cookiefile` — so precisamos apontar
para o arquivo quando ele existir.
"""
import os
import sys
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import helpers
from tests.apoio import YdlDeTeste, pasta_temporaria


class TestApplyCookiesFile(unittest.TestCase):
    def setUp(self):
        self.tmpdir = pasta_temporaria(self, "cookies_test_")

    def _write_cookies(self, conteudo="# Netscape HTTP Cookie File\n"):
        path = os.path.join(self.tmpdir, "cookies.txt")
        with open(path, "wb" if isinstance(conteudo, bytes) else "w") as f:
            f.write(conteudo)
        return path

    def _aplicar(self, opts=None, pasta=None):
        """Opts depois de helpers._apply_cookies_file (pasta padrao: self.tmpdir)."""
        opts = {} if opts is None else opts
        helpers._apply_cookies_file(opts, pasta or self.tmpdir)
        return opts

    def _assert_copia_de(self, opts, path):
        """O yt-dlp recebe uma copia com o mesmo conteudo, nunca o arquivo importado."""
        self.assertNotEqual(opts["cookiefile"], path)
        with open(opts["cookiefile"], "rb") as a, open(path, "rb") as b:
            self.assertEqual(a.read(), b.read())

    def test_cookiefile_apontado_quando_arquivo_existe(self):
        path = self._write_cookies()
        self._assert_copia_de(self._aplicar(), path)

    def test_yt_dlp_regravando_os_cookies_nao_estraga_o_importado(self):
        # 24/12/2026, no aparelho: o yt-dlp salva o cookiejar de volta no cookiefile ao fechar.
        # Quando o YouTube derrubou parte da sessao, ele regravou o cookies.txt importado sem
        # os cookies de login (5 -> 2) e a conta deixou de valer para os downloads seguintes.
        conteudo = "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t0\tSID\tabc123\n"
        path = self._write_cookies(conteudo)
        opts = self._aplicar()
        with open(opts["cookiefile"], "w") as f:
            f.write("# Netscape HTTP Cookie File\n")
        with open(path) as f:
            self.assertEqual(f.read(), conteudo)

    def test_sem_arquivo_nao_mexe_nas_opts(self):
        self.assertNotIn("cookiefile", self._aplicar({"format": "bestaudio/best"}))

    def test_diretorio_inexistente_nao_falha(self):
        self.assertNotIn("cookiefile", self._aplicar(pasta=os.path.join(self.tmpdir, "nope")))

    def test_cookies_vazio_ou_invalido_nao_seta_cookiefile(self):
        """RED: cookies.txt corrompido/truncado fazia o yt-dlp falhar TODA
        a playlist ('does not look like a Netscape format cookies file').
        O helper deve validar o formato antes de apontar o cookiefile."""
        # arquivo vazio (caso real: import corrompido)
        self._write_cookies("")
        self.assertNotIn("cookiefile", self._aplicar(), "cookies vazio não pode ser usado")

        # lixo binário / truncado
        self._write_cookies(b"\x00\x01\x02\xff\xfe\xfd" * 10)
        self.assertNotIn("cookiefile", self._aplicar(), "cookies binário não pode ser usado")

    def test_cookies_netscape_valido_seta_cookiefile(self):
        path = self._write_cookies("# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t0\tSID\tabc123\n")
        self._assert_copia_de(self._aplicar(), path)

    def test_cookies_sem_header_netscape_nao_seta(self):
        """Arquivo texto mas sem o header # Netscape não é aceitável."""
        self._write_cookies("SID=abc123; HSID=xyz; (formato errado de outra extensao)\n")
        self.assertNotIn("cookiefile", self._aplicar())

    def test_copia_de_cookies_quebrada_nao_vaza_temp(self):
        path = self._write_cookies()
        with mock.patch.object(helpers.shutil, "copyfile", side_effect=OSError("disco cheio")):
            opts = self._aplicar()
        self.assertNotIn("cookiefile", opts)
        sobras = [f for f in os.listdir(self.tmpdir) if f.startswith("ytdown_cookies_")]
        self.assertEqual(sobras, [], f"copia temporaria sem apagar: {sobras}")
        self.assertTrue(os.path.exists(path), "o cookies importado não pode ser tocado")

    def test_download_opts_recebe_cookiefile(self):
        """download_video deve propagar o cookiefile nas ydl_opts."""
        path = self._write_cookies()
        import download

        captured = {}

        class FakeYDL(YdlDeTeste):
            def __init__(self, opts):
                captured["opts"] = opts
                # Lê a cópia enquanto o yt-dlp ainda a usa: o finally de download_video
                # apaga ela depois, então não dá para reler no fim do teste.
                with open(opts["cookiefile"], "rb") as f:
                    captured["conteudo"] = f.read()

            def extract_info(self, *a, **kw):
                return {"_type": "video", "title": "t", "id": "1", "formats": [], "thumbnail": None}

            def prepare_filename(self, info):
                return "/tmp/nao_existe.mp4"

        with mock.patch.object(download, "_get_yt_dlp_module") as m_mod, \
             mock.patch.object(download, "_find_downloaded_file", return_value=None), \
             mock.patch("download.os.path.exists", return_value=False):
            m_mod.return_value.YoutubeDL = FakeYDL
            result = download.download_video(
                "https://www.youtube.com/watch?v=abc123",
                "/tmp/out.%(ext)s",
                format_type="audio",
                quality="192",
                app_files_dir=self.tmpdir,
            )

        self.assertIn("cookiefile", captured["opts"])
        self.assertNotEqual(captured["opts"]["cookiefile"], path)
        self.assertEqual(captured["conteudo"], open(path, "rb").read())
        # a cópia temporária é apagada após o download (não vaza cookies em /tmp)
        self.assertFalse(os.path.exists(captured["opts"]["cookiefile"]))
        import json
        payload = json.loads(result)
        # arquivo não existe -> falha esperada, mas o cookiefile foi aplicado
        self.assertFalse(payload.get("success"))

    def test_extract_info_none_retorna_falha_controlada(self):
        """Com ignoreerrors, video unico indisponivel retorna None do
        yt-dlp — deve virar falha controlada, nao AttributeError."""
        import download

        captured = {}

        class FakeYDL(YdlDeTeste):
            def __init__(self, opts):
                captured["opts"] = opts

            def extract_info(self, *a, **kw):
                return None

        with mock.patch.object(download, "_get_yt_dlp_module") as m_mod:
            m_mod.return_value.YoutubeDL = FakeYDL
            result = download.download_video(
                "https://www.youtube.com/watch?v=abc123",
                "/tmp/out.%(ext)s",
                format_type="audio",
                quality="192",
                app_files_dir=self.tmpdir,
            )

        import json
        payload = json.loads(result)
        self.assertFalse(payload.get("success"))
        self.assertIn("indisponível", payload.get("error", ""))
        self.assertTrue(captured["opts"].get("ignoreerrors"))


if __name__ == "__main__":
    unittest.main()
