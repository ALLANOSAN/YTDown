import importlib
import importlib.util
import json
import os
import re
import shutil
import sys
import tarfile
import tempfile
import threading
import zipfile
import hashlib
from datetime import datetime, timezone

from helpers import (
    _download_url_bytes,
    _failure_payload,
    _is_retryable_network_error,
    _parse_iso_datetime,
)

_RUNTIME_ROOT_DIR = "runtime_packages"
_UPDATE_META_FILENAME = "yt_dlp_update_meta.json"
_YT_DLP_MODULE = None
# Carga e descarga do yt-dlp numa thread por vez: com 2 downloads ao mesmo tempo os dois
# achavam o modulo vazio e importavam juntos, e a carga do runtime limpa o sys.modules no meio
# da outra. Reentrante: a carga do runtime chama _descarregar_yt_dlp por dentro.
_TRAVA_DO_YT_DLP = threading.RLock()
_DEFAULT_CHECK_CACHE_HOURS = 6


def _runtime_root(app_files_dir):
    return os.path.join(app_files_dir, _RUNTIME_ROOT_DIR)


def _runtime_yt_dlp_dir(app_files_dir):
    return os.path.join(_runtime_root(app_files_dir), "yt_dlp")


def _update_meta_path(app_files_dir):
    return os.path.join(_runtime_root(app_files_dir), _UPDATE_META_FILENAME)


def _read_update_meta(app_files_dir):
    try:
        with open(_update_meta_path(app_files_dir), "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def _write_update_meta(app_files_dir, data):
    os.makedirs(_runtime_root(app_files_dir), exist_ok=True)
    with open(_update_meta_path(app_files_dir), "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False)


def _import_yt_dlp_from_runtime(runtime_pkg):
    init_path = os.path.join(runtime_pkg, "__init__.py")
    if not os.path.exists(init_path):
        raise Exception("Pacote de runtime do yt_dlp inválido: __init__.py não encontrado")

    # O yt_dlp do APK pode já estar na memória: os submódulos dele (yt_dlp.version,
    # extratores) seriam reaproveitados e o pacote baixado se diria da versão velha.
    _descarregar_yt_dlp()

    spec = importlib.util.spec_from_file_location("yt_dlp", init_path)
    if spec is None or spec.loader is None:
        raise Exception("Falha ao criar spec para yt_dlp")

    module = importlib.util.module_from_spec(spec)
    module.__path__ = [runtime_pkg]
    sys.modules["yt_dlp"] = module
    spec.loader.exec_module(module)
    loaded_version = (
        getattr(getattr(module, "version", None), "__version__", None) or getattr(module, "__version__", None)
    )
    print(
        f"🔎 yt_dlp runtime import: runtime_pkg={runtime_pkg}, "
        f"__file__={getattr(module, '__file__', None)}, version={loaded_version}"
    )
    return module


def _descarregar_yt_dlp():
    """
    Tira o yt_dlp e TODOS os submódulos da memória, para a próxima importação ler
    o pacote recém-instalado. Tirar só sys.modules["yt_dlp"] mantinha yt_dlp.version
    e extratores velhos: o app seguia usando 2026.12.06 e dizia "já está atualizado".
    """
    global _YT_DLP_MODULE
    with _TRAVA_DO_YT_DLP:
        for nome in [m for m in sys.modules if m == "yt_dlp" or m.startswith("yt_dlp.")]:
            del sys.modules[nome]
        _YT_DLP_MODULE = None
        importlib.invalidate_caches()


def _get_yt_dlp_module(app_files_dir=None):
    global _YT_DLP_MODULE
    with _TRAVA_DO_YT_DLP:
        runtime_pkg = _runtime_yt_dlp_dir(app_files_dir) if app_files_dir else None
        do_runtime = bool(runtime_pkg) and os.path.isdir(runtime_pkg)
        if do_runtime and _runtime_root(app_files_dir) not in sys.path:
            sys.path.insert(0, _runtime_root(app_files_dir))
        if _YT_DLP_MODULE is None:
            _YT_DLP_MODULE = _import_yt_dlp_from_runtime(runtime_pkg) if do_runtime else importlib.import_module("yt_dlp")
        return _YT_DLP_MODULE


def _get_current_yt_dlp_version(app_files_dir=None):
    yt_dlp_module = _get_yt_dlp_module(app_files_dir)
    version = getattr(getattr(yt_dlp_module, "version", None), "__version__", None)
    if not version:
        # yt_dlp real: o __init__.py não expõe module.version após
        # spec_from_file_location — carrega o submódulo version explicitamente.
        try:
            version = getattr(importlib.import_module("yt_dlp.version"), "__version__", None)
        except Exception:
            pass
    alternative = getattr(yt_dlp_module, "__version__", None)
    version = version or alternative
    if version:
        return str(version)
    module_file = getattr(yt_dlp_module, "__file__", None)
    print(f"⚠️ yt_dlp current version unknown, module file={module_file}, fallback __version__={alternative}")
    return "unknown"


def _version_tuple(version):
    return tuple(int(part) for part in re.findall(r"\d+", str(version))[:4]) or (0,)


def _is_newer(latest, current):
    return _version_tuple(latest) > _version_tuple(current)


def _fetch_latest_yt_dlp_info():
    payload_bytes = _download_url_bytes(
        "https://pypi.org/pypi/yt-dlp/json", timeout=8, attempts=3, backoff_seconds=0.7, label="pypi_metadata"
    )
    payload = json.loads(payload_bytes.decode("utf-8"))

    latest_version = payload.get("info", {}).get("version")
    if not latest_version:
        raise Exception("Não foi possível obter a versão mais recente do yt-dlp")

    # Primeiro wheel universal; sem URL dele, o primeiro sdist.
    release_files = payload.get("releases", {}).get(latest_version, [])
    wheel = next((
        f for f in release_files
        if f.get("packagetype") == "bdist_wheel" and "py3-none-any" in f.get("filename", "")
    ), {})
    sdist = next((f for f in release_files if f.get("packagetype") == "sdist"), {})
    escolhido = wheel if wheel.get("url") else sdist

    if not escolhido.get("url"):
        raise Exception("Arquivo de atualização do yt-dlp não encontrado no PyPI")
    package_sha256 = escolhido.get("digests", {}).get("sha256")
    if not package_sha256:
        raise Exception("Hash SHA256 do pacote yt-dlp indisponível no PyPI")

    return {"latest_version": latest_version, "package_url": escolhido["url"], "package_sha256": package_sha256}


def _extract_runtime_package_archive(package_url, temp_package_path, extract_dir, is_safe_path):
    def recusar_zip_slip(nomes):
        for nome in nomes:
            if not is_safe_path(extract_dir, nome):
                raise Exception(f"Caminho inseguro detectado na extração (Zip Slip): {nome}")

    if package_url.endswith((".whl", ".zip")):
        with zipfile.ZipFile(temp_package_path, "r") as zf:
            recusar_zip_slip(zf.namelist())
            zf.extractall(extract_dir)
    elif package_url.endswith((".tar.gz", ".tgz")):
        with tarfile.open(temp_package_path, "r:gz") as tf:
            recusar_zip_slip(member.name for member in tf.getmembers())
            # filter="data" recusa symlink/hardlink que saia da pasta de extracao
            # (tarfile com filter; o aparelho e 3.14). A checa de nome nao vê o alvo
            # do link, então o filtro é o que barra o escape por symlink.
            tf.extractall(extract_dir, filter="data")
    else:
        raise Exception("Formato de pacote não suportado para atualização runtime")


def _is_safe_path(base, target):
    base_abs = os.path.abspath(base)
    alvo = os.path.abspath(os.path.join(base_abs, target))
    # startswith(base) pega "../base2/x": o prefixo casa sem o separador.
    return alvo == base_abs or alvo.startswith(base_abs + os.sep)


def _install_yt_dlp_package(app_files_dir, package_url, expected_sha256=None):
    os.makedirs(_runtime_root(app_files_dir), exist_ok=True)
    runtime_pkg = _runtime_yt_dlp_dir(app_files_dir)

    fd, temp_package_path = tempfile.mkstemp(suffix=".pkg")
    os.close(fd)
    extract_dir = tempfile.mkdtemp(prefix="yt_dlp_extract_")
    try:
        package_bytes = _download_url_bytes(
            package_url, timeout=30, attempts=3, backoff_seconds=1.0, label="yt_dlp_package"
        )
        with open(temp_package_path, "wb") as out:
            out.write(package_bytes)

        if expected_sha256:
            actual_sha256 = hashlib.sha256(package_bytes).hexdigest()
            if actual_sha256.lower() != str(expected_sha256).lower():
                raise Exception(
                    "Falha na verificação de integridade do pacote yt-dlp "
                    f"(esperado={expected_sha256}, atual={actual_sha256})"
                )

        _extract_runtime_package_archive(package_url, temp_package_path, extract_dir, _is_safe_path)

        source_pkg_dir = next((
            root for root, _, files in os.walk(extract_dir)
            if os.path.basename(root) == "yt_dlp" and "__init__.py" in files
        ), None)
        if not source_pkg_dir:
            raise Exception("Pacote de atualização inválido: diretório yt_dlp não encontrado")

        pkg_novo = runtime_pkg + ".novo"
        pkg_antigo = runtime_pkg + ".antigo"
        try:
            if os.path.isdir(pkg_novo):
                shutil.rmtree(pkg_novo)
            shutil.copytree(source_pkg_dir, pkg_novo)
            if os.path.isdir(runtime_pkg):
                os.rename(runtime_pkg, pkg_antigo)
            os.rename(pkg_novo, runtime_pkg)
        except Exception:
            if os.path.isdir(runtime_pkg):
                shutil.rmtree(runtime_pkg)
            if os.path.isdir(pkg_antigo):
                os.rename(pkg_antigo, runtime_pkg)
            raise
        if os.path.isdir(pkg_antigo):
            shutil.rmtree(pkg_antigo)
    finally:
        if os.path.exists(temp_package_path):
            os.remove(temp_package_path)
        if os.path.isdir(extract_dir):
            shutil.rmtree(extract_dir)


def _falha_de_rede(e, stage):
    return json.dumps(_failure_payload(str(e), stage=stage, retryable=_is_retryable_network_error(e)))


def check_yt_dlp_update(app_files_dir, force_remote=False, cache_hours=_DEFAULT_CHECK_CACHE_HOURS):
    try:
        meta = _read_update_meta(app_files_dir)
        ultima_checagem = None if force_remote else _parse_iso_datetime(meta.get("last_check_at"))
        em_cache = ultima_checagem is not None and (
            datetime.now(timezone.utc) - ultima_checagem.astimezone(timezone.utc)
        ).total_seconds() < cache_hours * 3600

        # Do cache só a versão publicada (precisa de rede). A instalada se lê
        # agora: a guardada ficava velha e mantinha o aviso por horas.
        current_version = _get_current_yt_dlp_version(app_files_dir)
        latest_info = None if em_cache else _fetch_latest_yt_dlp_info()
        latest_version = meta.get("latest_version", "unknown") if em_cache else latest_info["latest_version"]
        update_available = _is_newer(latest_version, current_version)
        if not em_cache:
            meta.update({
                "last_check_at": datetime.now(timezone.utc).isoformat(),
                "current_version": current_version,
                "latest_version": latest_version,
                "package_url": latest_info["package_url"],
                "package_sha256": latest_info["package_sha256"],
                "update_available": update_available,
            })
            _write_update_meta(app_files_dir, meta)
        return json.dumps({
            "success": True,
            "current_version": current_version,
            "latest_version": latest_version,
            "update_available": update_available,
            "cached": em_cache,
        })
    except Exception as e:
        return _falha_de_rede(e, "check_yt_dlp_update")


def _resultado_da_atualizacao(updated, current_version, latest_version, update_available, message):
    return json.dumps({
        "success": True,
        "updated": updated,
        "current_version": current_version,
        "latest_version": latest_version,
        "update_available": update_available,
        "message": message,
    })


def update_yt_dlp_if_needed(app_files_dir, force=False):
    try:
        check_result = json.loads(check_yt_dlp_update(app_files_dir, force_remote=force))
        if not check_result.get("success"):
            return json.dumps(check_result)

        current_version = check_result.get("current_version", "unknown")
        latest_version = check_result.get("latest_version", current_version)
        if not force and not check_result.get("update_available", False):
            return _resultado_da_atualizacao(False, current_version, latest_version, False, "yt-dlp já está atualizado")

        meta = _read_update_meta(app_files_dir)
        package_url, package_sha256 = meta.get("package_url"), meta.get("package_sha256")
        if not package_url or not package_sha256:
            latest_info = _fetch_latest_yt_dlp_info()
            package_url, package_sha256 = latest_info["package_url"], latest_info["package_sha256"]

        _install_yt_dlp_package(app_files_dir, package_url, package_sha256)
        _descarregar_yt_dlp()
        installed_version = _get_current_yt_dlp_version(app_files_dir)
        update_available = _is_newer(latest_version, installed_version)

        meta.update({
            "current_version": installed_version,
            "installed_runtime_version": installed_version,
            "latest_version": latest_version,
            "updated_at": datetime.now(timezone.utc).isoformat(),
            "package_sha256": package_sha256,
            "update_available": update_available,
        })
        _write_update_meta(app_files_dir, meta)
        return _resultado_da_atualizacao(
            installed_version != current_version, installed_version, latest_version, update_available,
            "yt-dlp atualizado com sucesso",
        )
    except Exception as e:
        return _falha_de_rede(e, "update_yt_dlp_if_needed")
