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


if __name__ == "__main__":
    unittest.main()
