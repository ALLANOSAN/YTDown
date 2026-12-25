"""Medicao dos motores de JavaScript no aparelho (MotorJsNoAparelhoTest, androidTest manual).

Roda um extract_info sem baixar e cronometra cada desafio de JavaScript resolvido, so com o motor
pedido: "webview" (ponte do motor_js.py, sem QuickJS) ou "quickjs" (libqjs_exe.so, WebView
desligada). Sem cache do yt-dlp, para medir o pior caso (primeira musica de cada player).
"""
import contextlib
import importlib
import json
import time

import download
import innertube
import motor_js
from logger import ChaquopyLogger
from runtime import _get_yt_dlp_module


class _Registro:
    """Logger do yt-dlp que repassa ao ChaquopyLogger e guarda os clientes que ele pediu."""

    def __init__(self):
        self.clientes = []

    def debug(self, msg):
        # "[youtube] Bdxs0g2HEmQ: Downloading tv samsung player API JSON"
        if "player API JSON" in msg:
            self.clientes.append(msg.split("Downloading ", 1)[-1].replace(" player API JSON", "").strip())
        ChaquopyLogger.debug(msg)

    def info(self, msg):
        ChaquopyLogger.info(msg)

    def warning(self, msg):
        ChaquopyLogger.warning(msg)

    def error(self, msg):
        ChaquopyLogger.error(msg)


@contextlib.contextmanager
def _cronometro(classe, tempos):
    """Mede cada _run_js_runtime de [classe] (o subprocesso do QuickJS ou a ponte da WebView)."""
    original = classe.__dict__.get("_run_js_runtime")

    def medido(self, stdin, /):
        inicio = time.monotonic()
        try:
            return original(self, stdin)
        finally:
            tempos.append(round((time.monotonic() - inicio) * 1000))

    classe._run_js_runtime = medido
    try:
        yield
    finally:
        classe._run_js_runtime = original


def _classe_do_motor(modulo, motor):
    pacote = modulo.__name__
    if motor == "quickjs":
        return importlib.import_module(f"{pacote}.extractor.youtube.jsc._builtin.quickjs").QuickJSJCP
    registro = importlib.import_module(f"{pacote}.extractor.youtube.jsc._registry")._jsc_providers.value
    return registro[motor_js.CHAVE_DO_PROVEDOR]


def opcoes_da_medicao(motor, native_lib_dir, credencial=None, clientes_de_navegador=False, modulo=None):
    """ydl_opts so com o motor pedido. Puro: testado no computador."""
    opcoes = {"quiet": False, "skip_download": True, "noplaylist": True, "cachedir": False,
              "logger": ChaquopyLogger, "remote_components": {"ejs:github"}}
    if motor == "quickjs":
        download._motor_de_js(opcoes, native_lib_dir)
        opcoes.pop("extractor_args", None)  # sem o ligado=sim a WebView fica indisponivel
        if "js_runtimes" not in opcoes:
            raise ValueError("libqjs_exe.so ausente")
    else:
        opcoes["js_runtimes"] = {}  # nenhum runtime externo: so a ponte
        opcoes["extractor_args"] = motor_js.argumentos_do_extrator()
    if credencial and modulo is not None:
        for chave, valor in innertube.argumentos_do_extrator(credencial, innertube.clientes_do_yt_dlp(modulo)).items():
            opcoes.setdefault("extractor_args", {}).setdefault(chave, {}).update(valor)
    download._clientes_de_navegador(opcoes, credencial, clientes_de_navegador)
    return opcoes


def medir_motor_js(video_id, motor="webview", native_lib_dir=None, app_files_dir=None,
                   credencial_json=None, clientes_de_navegador=False):
    """JSON {success, motor, total_ms, desafios_ms, audios, audios_com_url, formatos, clientes, error}."""
    inicio = time.monotonic()
    resultado = {"success": False, "motor": motor, "desafios_ms": []}
    try:
        modulo = _get_yt_dlp_module(app_files_dir)
        if motor == "webview" and not motor_js.registrar(modulo):
            raise RuntimeError("ponte da WebView ausente (definir_motor_js nao foi chamado?)")
        credencial = innertube.ler_credencial(credencial_json)
        opcoes = opcoes_da_medicao(motor, native_lib_dir, credencial, clientes_de_navegador, modulo)
        registro = _Registro()
        opcoes["logger"] = registro
        resultado["clientes"] = registro.clientes
        with _cronometro(_classe_do_motor(modulo, motor), resultado["desafios_ms"]):
            with modulo.YoutubeDL(opcoes) as ydl:
                info = ydl.extract_info(f"https://www.youtube.com/watch?v={video_id}", download=False)
        formatos = (info or {}).get("formats") or []
        audios = [f for f in formatos if f.get("acodec") not in (None, "none") and f.get("vcodec") in (None, "none")]
        resultado.update({
            "success": bool(audios),
            "audios": len(audios),
            "audios_com_url": sum(1 for f in audios if f.get("url")),
            "formatos": sorted({str(f.get("format_id")) for f in audios}),
        })
    except Exception as e:
        resultado["error"] = str(e)[:500]
    resultado["total_ms"] = round((time.monotonic() - inicio) * 1000)
    ChaquopyLogger.info(f"Medicao do motor {motor}: {json.dumps(resultado)}", category="FLOW")
    return json.dumps(resultado)
