"""O app pede ao YouTube o audio que ja esta no formato escolhido.

"bestaudio" escolhe o Opus (251) em todo video testado, mesmo com o M4A
(140) disponivel. Com M4A escolhido, o app baixava Opus e o ffmpeg
reconvertia o audio inteiro para AAC no celular. Medido no aparelho
(MT6899, musica de 3:23): reconverter ~4,5 s; so copiar o M4A ~0,2 s.
E reconverter de um formato com perdas para outro ainda piora o audio.
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import download  # noqa: E402


def _formato(codec):
    opts, _ = download._build_audio_download_options({}, codec, "192", True, "/tmp/x.%(ext)s")
    return opts["format"]


class TestFormatoDeAudio(unittest.TestCase):

    def test_m4a_pede_primeiro_o_m4a_pronto(self):
        self.assertTrue(_formato("m4a").startswith("bestaudio[ext=m4a]/"), _formato("m4a"))

    def test_aac_tambem_pede_o_m4a_pronto(self):
        self.assertTrue(_formato("aac").startswith("bestaudio[ext=m4a]/"), _formato("aac"))

    def test_opus_pede_primeiro_o_opus_pronto(self):
        self.assertTrue(_formato("opus").startswith("bestaudio[acodec=opus]/"), _formato("opus"))

    def test_sem_o_formato_pronto_cai_no_melhor_audio(self):
        for codec in ("m4a", "opus"):
            self.assertTrue(_formato(codec).endswith("/bestaudio/best"), _formato(codec))

    def test_mp3_continua_no_melhor_audio(self):
        # O YouTube nao tem MP3: reconverter e inevitavel, entao vale a melhor fonte.
        self.assertEqual(_formato("mp3"), "bestaudio/best")


@unittest.skipUnless(os.environ.get("YTDOWN_NETWORK_TESTS") == "1", "rede: YTDOWN_NETWORK_TESTS=1")
@unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("ffprobe"), "precisa de ffmpeg/ffprobe")
class TestFormatoDeAudioNaRede(unittest.TestCase):

    def test_m4a_sai_sem_reconverter(self):
        destino = tempfile.mkdtemp()
        try:
            saida = os.path.join(destino, "faixa.%(ext)s")
            opts, _ = download._build_audio_download_options(
                {"quiet": True, "no_warnings": True, "noplaylist": True, "outtmpl": saida,
                 "js_runtimes": {}, "ffmpeg_location": shutil.which("ffmpeg")},
                "m4a", "192", True, saida,
            )
            yt_dlp = download._get_yt_dlp_module(None)
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info("https://youtube.com/watch?v=CF9fH1gttaw", download=True)

            self.assertEqual(info["format_id"], "140", "tinha que baixar o M4A pronto")
            arquivo = os.path.join(destino, "faixa.m4a")
            sonda = json.loads(subprocess.run(
                ["ffprobe", "-v", "error", "-show_streams", "-of", "json", arquivo],
                capture_output=True, text=True, check=True).stdout)
            audio = sonda["streams"][0]
            self.assertEqual(audio["codec_name"], "aac")
            # Copiado: bitrate da fonte (~128k), nao os 192k de uma reconversao.
            self.assertLess(int(audio["bit_rate"]), 160_000, audio["bit_rate"])
        finally:
            shutil.rmtree(destino, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()
