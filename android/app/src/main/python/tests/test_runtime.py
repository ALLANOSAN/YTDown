"""Testes para runtime.py — verificação/atualização do yt-dlp sem repackaging.

Cobre: comparação de versão, check com/sem cache, update quando disponível,
update quando já atualizado, e integridade do meta json.
"""
import json
import os
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import runtime
from tests.apoio import pasta_temporaria


def _ultima(versao):
    """O que _fetch_latest_yt_dlp_info devolve; um dict novo por teste."""
    return {
        "latest_version": versao,
        "package_url": "https://example.com/yt_dlp.whl",
        "package_sha256": "abc123",
    }


class TestZipSlipRuntime(unittest.TestCase):
    def test_caminho_com_prefixo_completo_nao_e_seguro(self):
        from runtime import _is_safe_path

        base = "/tmp/ytdown_runtime_base"
        self.assertTrue(_is_safe_path(base, "yt_dlp/__init__.py"))
        self.assertFalse(_is_safe_path(base, "../base2/x"))
        self.assertFalse(_is_safe_path(base, "/etc/passwd"))

    def test_extrair_tar_com_traversal_recusa(self):
        import io
        import tarfile

        from runtime import _extract_runtime_package_archive, _is_safe_path

        with tempfile.TemporaryDirectory() as base:
            extract = os.path.join(base, "extract")
            os.makedirs(extract)
            pkg = os.path.join(base, "pkg.tar.gz")
            with tarfile.open(pkg, "w:gz") as tf:
                for nome in ("yt_dlp/__init__.py", "../base2/evil.txt"):
                    info = tarfile.TarInfo(nome)
                    info.size = 1
                    tf.addfile(info, io.BytesIO(b"x"))

            with self.assertRaises(Exception) as ctx:
                _extract_runtime_package_archive(pkg, pkg, extract, _is_safe_path)
            self.assertIn("Zip Slip", str(ctx.exception))
            self.assertFalse(os.path.exists(os.path.join(base, "base2", "evil.txt")))

    def test_extrair_tar_normal_funciona(self):
        import io
        import tarfile

        from runtime import _extract_runtime_package_archive, _is_safe_path

        with tempfile.TemporaryDirectory() as base:
            extract = os.path.join(base, "extract")
            os.makedirs(extract)
            pkg = os.path.join(base, "pkg.tar.gz")
            with tarfile.open(pkg, "w:gz") as tf:
                info = tarfile.TarInfo("yt_dlp/__init__.py")
                info.size = 1
                tf.addfile(info, io.BytesIO(b"x"))

            _extract_runtime_package_archive(pkg, pkg, extract, _is_safe_path)
            self.assertTrue(os.path.exists(os.path.join(extract, "yt_dlp", "__init__.py")))

    def test_extrair_tar_com_symlink_para_fora_recusa(self):
        # O checa de nome não vê o alvo do link: um symlink dentro do tar apontando
        # para fora da pasta de extracao nunca passaria em "Zip Slip".
        import io
        import tarfile

        from runtime import _extract_runtime_package_archive, _is_safe_path

        with tempfile.TemporaryDirectory() as base:
            extract = os.path.join(base, "extract")
            os.makedirs(extract)
            pkg = os.path.join(base, "pkg.tar.gz")
            with tarfile.open(pkg, "w:gz") as tf:
                info = tarfile.TarInfo("yt_dlp/__init__.py")
                info.size = 1
                tf.addfile(info, io.BytesIO(b"x"))
                link = tarfile.TarInfo("yt_dlp/para_fora")
                link.type = tarfile.SYMTYPE
                link.linkname = "../../evil.txt"
                tf.addfile(link)

            with self.assertRaises(Exception) as ctx:
                _extract_runtime_package_archive(pkg, pkg, extract, _is_safe_path)
            self.assertIn("outside", str(ctx.exception).lower())
            self.assertFalse(os.path.exists(os.path.join(base, "evil.txt")))


class TestVersionLogic(unittest.TestCase):
    def test_version_tuple_extrai_numeros(self):
        self.assertEqual(runtime._version_tuple("2026.08.11"), (2026, 8, 11))

    def test_version_tuple_sem_numeros(self):
        self.assertEqual(runtime._version_tuple("unknown"), (0,))

    def test_is_newer_detecta_versao_maior(self):
        self.assertTrue(runtime._is_newer("2026.08.11", "2026.01.01"))

    def test_is_newer_versao_menor(self):
        self.assertFalse(runtime._is_newer("2026.01.01", "2026.08.11"))

    def test_is_newer_versao_igual(self):
        self.assertFalse(runtime._is_newer("2026.08.11", "2026.08.11"))


class TestCheckUpdate(unittest.TestCase):
    def setUp(self):
        self.tmpdir = pasta_temporaria(self, "ytdlp_test_")

    def _meta_path(self):
        return os.path.join(
            self.tmpdir, "runtime_packages", "yt_dlp_update_meta.json"
        )

    @mock.patch.object(runtime, "_get_current_yt_dlp_version", return_value="2026.01.01")
    @mock.patch.object(runtime, "_fetch_latest_yt_dlp_info", return_value=_ultima("2026.08.11"))
    def test_check_sem_cache_detecta_update(self, mock_fetch, mock_ver):
        result = json.loads(runtime.check_yt_dlp_update(self.tmpdir))
        self.assertTrue(result["success"])
        self.assertEqual(result["current_version"], "2026.01.01")
        self.assertEqual(result["latest_version"], "2026.08.11")
        self.assertTrue(result["update_available"])
        self.assertFalse(result["cached"])
        # meta gravado
        meta = json.load(open(self._meta_path()))
        self.assertEqual(meta["latest_version"], "2026.08.11")
        self.assertEqual(meta["update_available"], True)

    @mock.patch.object(runtime, "_fetch_latest_yt_dlp_info")
    def test_check_com_cache_nao_consulta_rede(self, mock_fetch):
        from datetime import datetime, timedelta, timezone
        os.makedirs(os.path.join(self.tmpdir, "runtime_packages"), exist_ok=True)
        recent = (datetime.now(timezone.utc) - timedelta(minutes=5)).isoformat()
        with open(self._meta_path(), "w") as f:
            json.dump({
                "last_check_at": recent,
                "current_version": "2026.01.01",
                "latest_version": "2026.01.01",
                "update_available": False,
            }, f)
        result = json.loads(runtime.check_yt_dlp_update(self.tmpdir))
        self.assertTrue(result["success"])
        self.assertTrue(result["cached"])
        mock_fetch.assert_not_called()

    @mock.patch.object(runtime, "_get_current_yt_dlp_version", return_value="2026.01.01")
    @mock.patch.object(runtime, "_fetch_latest_yt_dlp_info", return_value=_ultima("2026.01.01"))
    def test_check_ja_atualizado(self, mock_fetch, mock_ver):
        result = json.loads(runtime.check_yt_dlp_update(self.tmpdir))
        self.assertTrue(result["success"])
        self.assertFalse(result["update_available"])


class TestUpdateIfNeeded(unittest.TestCase):
    def setUp(self):
        self.tmpdir = pasta_temporaria(self, "ytdlp_test_")

    @mock.patch.object(runtime, "_get_current_yt_dlp_version", return_value="2026.08.11")
    @mock.patch.object(runtime, "_install_yt_dlp_package")
    @mock.patch.object(runtime, "_fetch_latest_yt_dlp_info", return_value=_ultima("2026.08.11"))
    def test_update_ja_atualizado_nao_instala(self, mock_fetch, mock_install, mock_ver):
        result = json.loads(runtime.update_yt_dlp_if_needed(self.tmpdir))
        self.assertTrue(result["success"])
        self.assertFalse(result["updated"])
        mock_install.assert_not_called()

    @mock.patch.object(runtime, "_get_current_yt_dlp_version",
                       side_effect=["2026.01.01", "2026.08.11"])
    @mock.patch.object(runtime, "_install_yt_dlp_package")
    @mock.patch.object(runtime, "_fetch_latest_yt_dlp_info", return_value=_ultima("2026.08.11"))
    def test_update_disponivel_instala_e_atualiza_meta(self, mock_fetch, mock_install, mock_ver):
        result = json.loads(runtime.update_yt_dlp_if_needed(self.tmpdir))
        self.assertTrue(result["success"])
        self.assertTrue(result["updated"])
        mock_install.assert_called_once()
        meta = json.load(open(os.path.join(
            self.tmpdir, "runtime_packages", "yt_dlp_update_meta.json")))
        self.assertEqual(meta["current_version"], "2026.08.11")
        self.assertFalse(meta["update_available"])

    @mock.patch.object(runtime, "_install_yt_dlp_package",
                       side_effect=Exception("falha de rede simulada"))
    @mock.patch.object(runtime, "_fetch_latest_yt_dlp_info", return_value=_ultima("2026.08.11"))
    def test_update_falha_retorna_payload_erro(self, mock_fetch, mock_install):
        # versão atual fixa antiga: primeiro check retorna antiga, mas a instalação falha
        with mock.patch.object(runtime, "_get_current_yt_dlp_version",
                               return_value="2026.01.01"):
            result = json.loads(runtime.update_yt_dlp_if_needed(self.tmpdir))
        self.assertFalse(result["success"])
        self.assertIn("falha de rede simulada", result["error"])
        self.assertEqual(result["stage"], "update_yt_dlp_if_needed")


class TestCargaConcorrente(unittest.TestCase):
    """2 downloads ao mesmo tempo chamavam _get_yt_dlp_module com o modulo ainda nao carregado:
    as duas threads importavam o yt-dlp, e a do runtime limpa o sys.modules no meio da outra."""

    def setUp(self):
        self._antes = runtime._YT_DLP_MODULE
        runtime._YT_DLP_MODULE = None
        self.addCleanup(setattr, runtime, "_YT_DLP_MODULE", self._antes)

    def test_duas_threads_carregam_uma_vez(self):
        import threading
        import time
        cargas = []
        modulo = object()

        def importar_devagar(nome):
            cargas.append(nome)
            time.sleep(0.2)
            return modulo

        vistos = []
        with mock.patch.object(runtime.importlib, "import_module", side_effect=importar_devagar):
            threads = [threading.Thread(target=lambda: vistos.append(runtime._get_yt_dlp_module(None))) for _ in range(4)]
            for t in threads:
                t.start()
            for t in threads:
                t.join()
        self.assertEqual(cargas, ["yt_dlp"])
        self.assertEqual(vistos, [modulo] * 4)


if __name__ == "__main__":
    unittest.main()
