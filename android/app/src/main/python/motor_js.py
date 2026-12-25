"""Ponte para o yt-dlp resolver os desafios de JavaScript do YouTube na WebView do app.

24/12/2026, no aparelho: o QuickJS embutido (interpretador, sem JIT) levava ~11,5 s + ~7,5 s
por musica, um por player (-tcl e -tv). A WebView do Android roda V8 com JIT.

Como funciona: o yt-dlp escolhe o provedor de desafios pela preferencia (deno 1000, node 900,
quickjs 850). Registramos um provedor nosso, subclasse da base do ejs do PROPRIO yt-dlp
carregado (o de runtime, se houver), com preferencia acima de todos. Ele monta exatamente o
script que o QuickJS receberia (lib + core do yt-dlp-ejs + player + console.log do resultado) e,
em vez de um subprocesso, entrega o texto ao objeto Kotlin (MotorJsDaWebView.avaliar), que
devolve o que o console.log imprimiu. Erro ou tempo esgotado viram JsChallengeProviderError e o
diretor do yt-dlp tenta o proximo provedor, o QuickJS.

O provedor so fica disponivel no YoutubeDL que pede (extractor_args "youtubejsc-webview":
ligado=sim, posto pelo download.py): com um motor de JS o yt-dlp troca os clientes padrao
(visionos -> tv_samsung + visionos) e baixa o player, o que deixaria o fetch e a checagem de
disponibilidade mais lentos.
"""
import importlib
import threading
import time

from logger import ChaquopyLogger

# Nome da classe: o yt-dlp tira o sufixo JCP e usa o resto como chave e nos extractor_args.
CHAVE_DO_PROVEDOR = "WebView"
CHAVE_DOS_AJUSTES = "youtubejsc-webview"
PREFERENCIA = 1100  # acima do deno (1000), node (900) e quickjs (850)
PAUSA_APOS_FALHA_S = 300  # 5 min, como o PO token: durante a pausa o QuickJS resolve

_trava = threading.RLock()
_motor = None
_pausado_ate = 0.0
_registros = {}  # id(registro de provedores) -> funcao de preferencia que registramos
_relogio = time.monotonic


def definir_motor_js(motor):
    """Kotlin entrega o MotorJsDaWebView uma vez (YtDlpWrapper, antes do primeiro download).
    [motor] precisa de avaliar(script: str) -> str; None desliga a ponte."""
    global _motor, _pausado_ate
    with _trava:
        _motor = motor
        _pausado_ate = 0.0
    ChaquopyLogger.debug(f"Motor de JS da WebView {'entregue' if motor is not None else 'removido'}", category="FLOW")
    return '{"success": true}'


def argumentos_do_extrator():
    """extractor_args que ligam o provedor num YoutubeDL (o download.py poe; fetch nao)."""
    return {CHAVE_DOS_AJUSTES: {"ligado": ["sim"]}}


def disponivel():
    with _trava:
        return _motor is not None and _relogio() >= _pausado_ate


def avaliar(script):
    """Roda [script] na WebView e devolve a saida. Levanta se a ponte falhar (e entra em pausa)."""
    global _pausado_ate
    with _trava:
        motor = _motor
    if motor is None:
        raise RuntimeError("sem motor de JS da WebView")
    inicio = _relogio()
    try:
        saida = motor.avaliar(script)
        if saida is None:
            raise RuntimeError("WebView devolveu saida vazia")
        saida = str(saida)
    except Exception as e:
        with _trava:
            _pausado_ate = _relogio() + PAUSA_APOS_FALHA_S
        ChaquopyLogger.error(
            f"Motor de JS da WebView falhou ({str(e)[:200]}); QuickJS assume por {PAUSA_APOS_FALHA_S} s",
            category="FLOW",
        )
        raise
    ChaquopyLogger.debug(
        f"Desafio de JS na WebView: {len(script) // 1024} KB em {(_relogio() - inicio) * 1000:.0f} ms",
        category="FLOW",
    )
    return saida


def registrar(modulo):
    """Registra o provedor no yt-dlp [modulo] (o carregado agora, de runtime ou do APK).

    Idempotente: o registro do yt-dlp e global e so e refeito quando o runtime.py recarrega o
    pacote (registro novo, vazio). Sem ponte, ou se a API de desafios mudou, nao registra nada e
    devolve False: o yt-dlp segue no QuickJS como antes."""
    with _trava:
        if _motor is None:
            return False
        try:
            pecas = _pecas_do_yt_dlp(modulo)
        except Exception as e:
            ChaquopyLogger.debug(f"API de desafios do yt-dlp indisponivel ({e}); WebView fora", category="FLOW")
            return False
        registro, preferencias, provider, ejs = pecas
        if CHAVE_DO_PROVEDOR in registro.value:
            return True
        try:
            classe = _criar_classe(ejs.EJSBaseJCP, provider.JsChallengeProviderError)
            provider.register_provider(classe)
            antes = set(preferencias.value)
            provider.register_preference(classe)(_preferencia)
            _registros[id(registro.value)] = (registro, preferencias, set(preferencias.value) - antes)
        except Exception as e:
            registro.value.pop(CHAVE_DO_PROVEDOR, None)
            ChaquopyLogger.error(f"Falha ao registrar o motor de JS da WebView: {e}", category="FLOW")
            return False
    ChaquopyLogger.debug("Motor de JS da WebView registrado no yt-dlp", category="FLOW")
    return True


def _pecas_do_yt_dlp(modulo):
    """Classes do yt-dlp carregado, conferindo o que o provedor usa. Levanta se faltar algo."""
    pacote = modulo.__name__
    jsc = f"{pacote}.extractor.youtube.jsc"
    registro_mod = importlib.import_module(f"{jsc}._registry")
    provider = importlib.import_module(f"{jsc}.provider")
    ejs = importlib.import_module(f"{jsc}._builtin.ejs")
    base = ejs.EJSBaseJCP
    for nome in ("_run_js_runtime", "_construct_stdin", "_real_bulk_solve", "is_available"):
        if not callable(getattr(base, nome, None)):
            raise AttributeError(f"EJSBaseJCP sem {nome}")
    for nome in ("register_provider", "register_preference", "JsChallengeProviderError"):
        if not hasattr(provider, nome):
            raise AttributeError(f"jsc.provider sem {nome}")
    return registro_mod._jsc_providers, registro_mod._jsc_preferences, provider, ejs


def _preferencia(provedor, pedidos):
    return PREFERENCIA if disponivel() else 0


def _criar_classe(base, erro_do_provedor):
    class WebViewJCP(base):
        PROVIDER_NAME = "webview"
        JS_RUNTIME_NAME = "webview"
        PROVIDER_VERSION = "1.0.0"
        BUG_REPORT_LOCATION = "YTDown (motor_js.py)"

        def is_available(self):
            # A base olha o js_runtimes do YoutubeDL; aqui o "runtime" e a ponte do Kotlin.
            ligado = self._configuration_arg("ligado", ["nao"])[0] == "sim"
            return ligado and getattr(self, "_available", True) and disponivel()

        def _run_js_runtime(self, stdin, /):
            if not getattr(self, "_ENABLE_PREPROCESSED_PLAYER_CACHE", False):
                stdin = _sem_player_preprocessado(stdin)
            try:
                return avaliar(stdin)
            except Exception as e:
                raise erro_do_provedor(f"WebView: {e}") from e

    return WebViewJCP


_PEDE_PREPROCESSADO = '"output_preprocessed": true'


def _sem_player_preprocessado(script):
    """Desliga o output_preprocessed do pedido (o json.dumps no fim do script). Com o cache desligado
    o yt-dlp descarta o player preprocessado, que voltava com ~4,8 MB pela WebView e pelo Chaquopy.
    So a ultima ocorrencia: o player vai dentro de uma string JSON, com as aspas escapadas."""
    i = script.rfind(_PEDE_PREPROCESSADO)
    if i < 0:
        return script
    return script[:i] + '"output_preprocessed": false' + script[i + len(_PEDE_PREPROCESSADO):]


def _desfazer_registro(modulo):
    """So para os testes: tira o provedor e a preferencia do registro global do yt-dlp."""
    with _trava:
        try:
            registro, preferencias, _, _ = _pecas_do_yt_dlp(modulo)
        except Exception:
            return
        registro.value.pop(CHAVE_DO_PROVEDOR, None)
        guardado = _registros.pop(id(registro.value), None)
        if guardado:
            preferencias.value.difference_update(guardado[2])


def _reiniciar_para_teste():
    global _motor, _pausado_ate, _relogio
    with _trava:
        _motor = None
        _pausado_ate = 0.0
        _relogio = time.monotonic
