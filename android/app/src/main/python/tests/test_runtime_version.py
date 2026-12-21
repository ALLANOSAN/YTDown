"""Testes para runtime.py — leitura de versão do yt_dlp runtime package."""
import json
import os
import shutil
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import runtime

FAKE_INIT = """\
# pacote minimo que NAO expoe version attr (como o yt_dlp real)
def _noop():
    pass
"""

FAKE_VERSION_PY = """\
__version__ = "2099.01.02"
"""


class TestRuntimeVersionRead(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.mkdtemp(prefix="ytdlp_ver_")
        self.pkg = os.path.join(
            self.tmpdir, "runtime_packages", "yt_dlp"
        )
        os.makedirs(self.pkg, exist_ok=True)
        with open(os.path.join(self.pkg, "__init__.py"), "w") as f:
            f.write(FAKE_INIT)
        with open(os.path.join(self.pkg, "version.py"), "w") as f:
            f.write(FAKE_VERSION_PY)

    def tearDown(self):
        runtime._YT_DLP_MODULE = None
        for nome in [m for m in sys.modules if m == "yt_dlp" or m.startswith("yt_dlp.")]:
            sys.modules.pop(nome, None)
        shutil.rmtree(self.tmpdir, ignore_errors=True)

    def test_le_versao_do_version_py_quando_attr_nao_existe_no_init(self):
        # RED: o yt_dlp real nao expoe module.version apos spec_from_file_location
        version = runtime._get_current_yt_dlp_version(self.tmpdir)
        self.assertEqual(version, "2099.01.02")


    def test_depois_de_instalar_le_a_versao_nova_e_nao_a_da_memoria(self):
        # Visto no aparelho: o wheel 2026.12.12 foi extraido no disco, mas o
        # app seguiu lendo 2026.12.06 e dizia "yt-dlp ja esta atualizado". So
        # sys.modules["yt_dlp"] saia da memoria; yt_dlp.version (e os
        # extratores) continuavam os velhos ate fechar o app.
        self.assertEqual(runtime._get_current_yt_dlp_version(self.tmpdir), "2099.01.02")

        def instalar_versao_nova(app_files_dir, package_url, expected_sha256=None):
            # Como _install_yt_dlp_package: apaga a pasta (e o __pycache__) e
            # copia o pacote novo.
            shutil.rmtree(self.pkg)
            os.makedirs(self.pkg)
            with open(os.path.join(self.pkg, "__init__.py"), "w") as f:
                f.write(FAKE_INIT)
            with open(os.path.join(self.pkg, "version.py"), "w") as f:
                f.write('__version__ = "2099.02.03"\n')

        novidade = {"latest_version": "2099.02.03", "package_url": "u", "package_sha256": "h"}
        with mock.patch.object(runtime, "_fetch_latest_yt_dlp_info", return_value=novidade), \
                mock.patch.object(runtime, "_install_yt_dlp_package", side_effect=instalar_versao_nova):
            resultado = json.loads(runtime.update_yt_dlp_if_needed(self.tmpdir, force=True))

        self.assertTrue(resultado["success"], resultado)
        self.assertEqual(resultado["current_version"], "2099.02.03")
        self.assertTrue(resultado["updated"])
        self.assertFalse(resultado["update_available"])
        self.assertNotIn("yt_dlp.version", [m for m in sys.modules if sys.modules[m] is None])
        self.assertEqual(runtime._get_current_yt_dlp_version(self.tmpdir), "2099.02.03")

    def test_yt_dlp_embutido_ja_importado_nao_vaza_para_o_baixado(self):
        # Visto no aparelho (21/12/2026): a MainActivity fazia
        # py.getModule("yt_dlp") ao abrir, importando o yt_dlp do APK
        # (2026.12.06) com yt_dlp.version e os extratores. O baixado (12.12)
        # entrava por cima so como modulo principal e reaproveitava os
        # submodulos velhos: o app se dizia 12.06 e pedia atualizacao a cada
        # abertura, mesmo com a 12.12 instalada.
        embutido = os.path.join(self.tmpdir, "embutido")
        os.makedirs(os.path.join(embutido, "yt_dlp"))
        with open(os.path.join(embutido, "yt_dlp", "__init__.py"), "w") as f:
            f.write("from .version import __version__\n")
        with open(os.path.join(embutido, "yt_dlp", "version.py"), "w") as f:
            f.write('__version__ = "2026.12.06"\n')
        sys.path.insert(0, embutido)
        try:
            import yt_dlp.version  # noqa: F401  (como o import da MainActivity)
            self.assertEqual(sys.modules["yt_dlp.version"].__version__, "2026.12.06")

            self.assertEqual(runtime._get_current_yt_dlp_version(self.tmpdir), "2099.01.02")
            self.assertTrue(sys.modules["yt_dlp.version"].__file__.startswith(self.pkg))
        finally:
            sys.path.remove(embutido)

    def test_cache_da_verificacao_nao_guarda_a_versao_instalada(self):
        # Visto no aparelho: o cache da verificacao (horas) dizia "atual
        # 2026.12.06, ha atualizacao" mesmo com a 12.12 ja carregada, e o
        # aviso seguia ate o cache vencer. So a versao publicada precisa de
        # rede; a instalada se le do disco a cada vez.
        from datetime import datetime, timezone
        runtime._write_update_meta(self.tmpdir, {
            "last_check_at": datetime.now(timezone.utc).isoformat(),
            "current_version": "2026.12.06",
            "latest_version": "2099.01.02",
            "update_available": True,
        })

        resultado = json.loads(runtime.check_yt_dlp_update(self.tmpdir))

        self.assertTrue(resultado["cached"])
        self.assertEqual(resultado["current_version"], "2099.01.02")
        self.assertFalse(resultado["update_available"])


if __name__ == "__main__":
    unittest.main()
