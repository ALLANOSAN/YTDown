"""Testes de montagem das opções do yt-dlp.

Bug: _build_video_download_options devolvia output_path=None, e o caller gravava
None em ydl_opts["outtmpl"] (download.py já tinha o caminho antes da chamada).
"""
import json
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from download_opcoes import _build_download_options


class TestBuildDownloadOptions(unittest.TestCase):
    def test_video_devolve_o_output_path(self):
        opts, path = _build_download_options(
            {"outtmpl": "/tmp/videos/clip.mp4"}, "video", "mp4", "1080", True, "/tmp/videos/clip.mp4"
        )
        self.assertEqual(path, "/tmp/videos/clip.mp4")
        self.assertEqual(opts["outtmpl"], "/tmp/videos/clip.mp4")

    def test_audio_devolve_o_output_path(self):
        opts, path = _build_download_options(
            {"outtmpl": "/tmp/audio/track.m4a"}, "audio", "m4a", "192", True, "/tmp/audio/track.m4a"
        )
        self.assertEqual(path, "/tmp/audio/track.m4a")
        self.assertEqual(opts["outtmpl"], "/tmp/audio/track.m4a")
        self.assertIn("FFmpegExtractAudio", opts["postprocessors"][0]["key"])

    def test_audio_ffmpeg_grava_outtmpl_quando_opts_nao_tem(self):
        # Sem outtmpl o yt-dlp escrevia o nome padrao e o FFmpegExtractAudio
        # converte esse arquivo: o resultado caía em outro caminho que o worker não conhece.
        opts, path = _build_download_options({}, "audio", "m4a", "192", True, "/tmp/audio/track.m4a")
        self.assertEqual(opts["outtmpl"], "/tmp/audio/track.m4a")


if __name__ == "__main__":
    unittest.main()