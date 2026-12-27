#!/usr/bin/env python3
"""
Check app state - Verifies installation, running status, and version of YTDown app.
"""

import sys
from pathlib import Path
from typing import Optional

sys.path.insert(0, str(Path(__file__).parent))

import common


PACKAGE_NAME = common.resolve_package("com.example.ytdown") or "com.example.ytdown"
APP_DISPLAY_NAME = "YTDown"

# Permissões de runtime que o código realmente pede: MainActivity.kt só pede
# POST_NOTIFICATIONS, e só no Android 13+ (API 33). As outras do manifest
# (WAKE_LOCK, FOREGROUND_SERVICE...) não são de runtime — exigir elas daria
# falso negativo em aparelhos onde o app nunca pediu.
PERMISSOES_OBRIGATORIAS = {
    "android.permission.POST_NOTIFICATIONS": 33,
}


def _sdk_atual() -> "Optional[int]":
    """SDK do aparelho, ou None se nao der para ler (nunca 0: 0 significaria
    "Android antigo" e faria um check exigir permissao que nao existe)."""
    success, output = common.run_adb("adb shell getprop ro.build.version.sdk")
    if not success:
        return None
    try:
        return int(output.strip())
    except (AttributeError, ValueError):
        return None


def check_app_installed() -> bool:
    """Check if YTDown app is installed.

    Compara pacote exato: `pm list packages | grep` casava com
    com.example.ytdown.native.test (o runner de instrumentacao) e com pacotes
    que só contem a string como prefixo.
    """
    common.print_info(f"Checking if {APP_DISPLAY_NAME} is installed...")

    if common.check_package_installed(PACKAGE_NAME):
        common.print_success(f"{APP_DISPLAY_NAME} is installed")
        return True
    else:
        common.print_error(f"{APP_DISPLAY_NAME} is NOT installed")
        return False


def check_app_running() -> bool:
    """Check if YTDown app is currently running (processo com o nome exato)."""
    common.print_info(f"Checking if {APP_DISPLAY_NAME} is running...")

    if common.check_app_running(PACKAGE_NAME):
        common.print_success(f"{APP_DISPLAY_NAME} is running")
        return True
    else:
        common.print_warning(f"{APP_DISPLAY_NAME} is NOT running")
        return False


def check_app_version() -> bool:
    """Check YTDown app version."""
    common.print_info(f"Checking {APP_DISPLAY_NAME} version...")

    success, output = common.run_adb(
        f"adb shell dumpsys package {PACKAGE_NAME} | grep versionName"
    )

    if success and output:
        version_line = output.strip()
        version = version_line.split('=')[-1].strip() if '=' in version_line else "Unknown"
        common.print_success(f"Version: {version}")
        return True
    else:
        common.print_warning("Could not retrieve version info")
        return False


def check_app_permissions() -> bool:
    """Exige as permissões de runtime que o app usa — não qualquer permissão.

    Antes bastava achar uma linha 'granted=true' (o aparelho tem 12) e o check
    passava mesmo com POST_NOTIFICATIONS negada.
    """
    common.print_info(f"Checking {APP_DISPLAY_NAME} permissions...")

    sdk = _sdk_atual()
    if sdk is None:
        # Sem o SDK nao sabemos quais permissoes existem na versao do aparelho:
        # exigir uma seria chute. "Nao aplica" e um aviso visivel, nao um verde
        # silencioso — mas tambem nao reprova um app que pode estar correto.
        common.print_warning("SDK desconhecido: verificação de permissões não aplicável")
        return True

    obrigatorias = {
        permissao: minimo
        for permissao, minimo in PERMISSOES_OBRIGATORIAS.items()
        if sdk >= minimo
    }
    if not obrigatorias:
        common.print_warning("Sem permissões de runtime obrigatórias nesta versão do Android")
        return True

    success, output = common.run_adb(f"adb shell dumpsys package {PACKAGE_NAME}")
    if not success or not output:
        common.print_warning("Could not retrieve permissions")
        return False

    faltando = []
    for permissao in obrigatorias:
        # dumpsys lista cada uma como "android.permission.X: granted=true" em
        # "requested permissions"/"runtime permissions"; sem a linha, ou com
        # granted=false, não está concedida.
        concedida = any(
            linha.strip().startswith(permissao + ":") and "granted=true" in linha
            for linha in output.splitlines()
        )
        if not concedida:
            faltando.append(permissao)

    if faltando:
        common.print_error(f"Permissões não concedidas: {', '.join(faltando)}")
        common.print_info(
            "Reinstalar apaga a concessão. Rode "
            "scripts/test_automation/run_tests.py, que concede POST_NOTIFICATIONS "
            "no setup antes de rodar este check."
        )
        return False

    common.print_success(f"Permissions check completed ({len(obrigatorias)} exigida(s))")
    return True


def run_checks() -> bool:
    """Run all app state checks."""
    common.print_header(f"{APP_DISPLAY_NAME} State Check")

    if not common.check_adb_connected():
        return False

    results = {
        "installed": check_app_installed(),
        "running": check_app_running(),
        "version": check_app_version(),
        "permissions": check_app_permissions()
    }

    print("\n" + "=" * 40)
    print("SUMMARY:")
    print("=" * 40)

    all_passed = True
    for check, passed in results.items():
        status = f"{common.Colors.GREEN}PASS{common.Colors.RESET}" if passed \
                 else f"{common.Colors.RED}FAIL{common.Colors.RESET}"
        print(f"  {check.capitalize()}: {status}")
        if not passed:
            all_passed = False

    return all_passed


if __name__ == "__main__":
    try:
        success = run_checks()
        sys.exit(0 if success else 1)
    except KeyboardInterrupt:
        print("\n\nInterrupted by user")
        sys.exit(1)
    except Exception as e:
        common.print_error(f"Unexpected error: {e}")
        sys.exit(1)