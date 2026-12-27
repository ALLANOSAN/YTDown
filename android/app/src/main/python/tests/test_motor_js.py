"""Ponte para o yt-dlp resolver os desafios de JavaScript na WebView do app (motor_js.py).

24/12/2026, no aparelho: o QuickJS embutido (interpretador, sem JIT) levava ~11,5 s + ~7,5 s de
JavaScript por musica (players -tcl e -tv). A WebView do Android roda V8 com JIT. O provedor
nosso entrega o mesmo script que o QuickJS receberia a um objeto Kotlin e devolve a saida; se a
ponte falha, o yt-dlp cai no QuickJS sozinho (o diretor de desafios tenta o proximo provedor).
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import types
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import yt_dlp  # noqa: E402

import download  # noqa: E402
import motor_js  # noqa: E402

PLAYER = "https://www.youtube.com/s/player/abcd1234/player_ias.vflset/en_US/base.js"


class MotorFalso:
    """Faz o papel do MotorJsDaWebView: recebe o script inteiro e devolve o que o console.log imprimiu."""

    def __init__(self, saida=None, erro=None):
        self.saida = saida
        self.erro = erro
        self.scripts = []

    def avaliar(self, script):
        self.scripts.append(script)
        if self.erro:
            raise self.erro
        return self.saida


def _resposta_n(dados):
    return json.dumps({"type": "result", "responses": [{"type": "result", "data": dados}]})


class BaseDoMotor(unittest.TestCase):

    def setUp(self):
        motor_js._reiniciar_para_teste()
        self.addCleanup(motor_js._reiniciar_para_teste)
        self.addCleanup(motor_js._desfazer_registro, yt_dlp)

    def _registro(self):
        from yt_dlp.extractor.youtube.jsc._registry import _jsc_providers
        return _jsc_providers.value

    def _provedor(self, motor, opcoes=None, ligado=True):
        motor_js.definir_motor_js(motor)
        self.assertTrue(motor_js.registrar(yt_dlp))
        from yt_dlp.extractor.youtube.pot._provider import IEContentProviderLogger
        from yt_dlp.extractor.youtube.pot._director import YoutubeIEContentProviderLogger
        params = {"quiet": True, "cachedir": False}
        if ligado:
            params["extractor_args"] = motor_js.argumentos_do_extrator()
        params.update(opcoes or {})
        ydl = yt_dlp.YoutubeDL(params)
        self.addCleanup(ydl.close)
        ie = ydl.get_info_extractor("Youtube")
        ie._load_player = lambda video_id, player_url, fatal=True: "var codigo_do_player = 1;"
        classe = self._registro()[motor_js.CHAVE_DO_PROVEDOR]
        ajustes = params.get("extractor_args", {}).get(motor_js.CHAVE_DOS_AJUSTES, {})
        logger = YoutubeIEContentProviderLogger(ie, "jsc:webview", log_level=IEContentProviderLogger.LogLevel.ERROR)
        return classe(ie, logger, ajustes)

    def _pedido_n(self, desafios=("abc",)):
        from yt_dlp.extractor.youtube.jsc.provider import JsChallengeRequest, JsChallengeType, NChallengeInput
        return JsChallengeRequest(JsChallengeType.N, NChallengeInput(PLAYER, list(desafios)), "vid")


class TestRegistro(BaseDoMotor):

    def test_sem_ponte_nao_registra(self):
        self.assertFalse(motor_js.registrar(yt_dlp))
        self.assertNotIn(motor_js.CHAVE_DO_PROVEDOR, self._registro())

    def test_com_ponte_registra_uma_vez_so(self):
        from yt_dlp.extractor.youtube.jsc._registry import _jsc_preferences
        antes = len(_jsc_preferences.value)
        motor_js.definir_motor_js(MotorFalso())
        self.assertTrue(motor_js.registrar(yt_dlp))
        self.assertTrue(motor_js.registrar(yt_dlp))
        self.assertIn(motor_js.CHAVE_DO_PROVEDOR, self._registro())
        self.assertEqual(len(_jsc_preferences.value), antes + 1)

    def test_api_do_yt_dlp_mudou_nao_registra_nada(self):
        # yt-dlp atualizado em runtime sem a base do ejs: nada registrado, nada levantado.
        motor_js.definir_motor_js(MotorFalso())
        falso = types.ModuleType("yt_dlp_falso")
        self.assertFalse(motor_js.registrar(falso))
        self.assertNotIn(motor_js.CHAVE_DO_PROVEDOR, self._registro())

    def test_preferencia_acima_do_quickjs(self):
        from yt_dlp.extractor.youtube.jsc._registry import _jsc_preferences
        provedor = self._provedor(MotorFalso())
        nota = sum(p(provedor, [self._pedido_n()]) for p in _jsc_preferences.value)
        self.assertGreater(nota, 1000)  # deno 1000, node 900, quickjs 850


class TestDisponibilidade(BaseDoMotor):

    def test_disponivel_so_quando_o_download_pede(self):
        # fetch/availability nao pedem: sem motor de JS o yt-dlp segue nos clientes sem JS.
        self.assertFalse(self._provedor(MotorFalso(), ligado=False).is_available())
        self.assertTrue(self._provedor(MotorFalso()).is_available())

    def test_falha_poe_em_pausa_e_o_yt_dlp_cai_no_proximo(self):
        relogio = [1000.0]
        motor_js._relogio = lambda: relogio[0]
        provedor = self._provedor(MotorFalso(erro=RuntimeError("tempo esgotado")))
        from yt_dlp.extractor.youtube.jsc.provider import JsChallengeProviderError
        with self.assertRaises(JsChallengeProviderError):
            list(provedor.bulk_solve([self._pedido_n()]))
        self.assertFalse(provedor.is_available())
        relogio[0] += motor_js.PAUSA_APOS_FALHA_S + 1
        self.assertTrue(provedor.is_available())


class TestResolucao(BaseDoMotor):

    def test_entrega_o_script_do_ejs_e_le_a_saida(self):
        motor = MotorFalso(saida=_resposta_n({"abc": "xyz"}))
        provedor = self._provedor(motor)
        respostas = list(provedor.bulk_solve([self._pedido_n()]))
        self.assertEqual(len(respostas), 1)
        self.assertIsNone(respostas[0].error)
        self.assertEqual(respostas[0].response.output.results, {"abc": "xyz"})
        script = motor.scripts[0]
        # O mesmo script que o QuickJS recebe: lib + core do ejs, o player e o console.log final.
        self.assertIn("jsc.default(", script)
        self.assertIn("codigo_do_player", script)
        self.assertIn("console.log(", script)

    def test_nao_pede_o_player_preprocessado_de_volta(self):
        # Sem o cache de player preprocessado (desligado no yt-dlp), a saida trazia ~4,8 MB de
        # volta pela WebView e pelo Chaquopy so para o Python jogar fora (medido em 24/12/2026).
        motor = MotorFalso(saida=_resposta_n({"abc": "xyz"}))
        list(self._provedor(motor).bulk_solve([self._pedido_n()]))
        self.assertIn('"output_preprocessed": false', motor.scripts[0])
        self.assertNotIn('"output_preprocessed": true', motor.scripts[0])

    def test_troca_so_a_ultima_ocorrencia(self):
        script = 'x = "\\"output_preprocessed\\": true"; f({"output_preprocessed": true})'
        trocado = motor_js._sem_player_preprocessado(script)
        self.assertTrue(trocado.endswith('f({"output_preprocessed": false})'))
        self.assertTrue(trocado.startswith('x = "\\"output_preprocessed\\": true"'))
        self.assertEqual(motor_js._sem_player_preprocessado("sem a chave"), "sem a chave")

    def test_saida_invalida_vira_erro_do_provedor(self):
        from yt_dlp.extractor.youtube.jsc.provider import JsChallengeProviderError
        provedor = self._provedor(MotorFalso(saida=None))
        with self.assertRaises(JsChallengeProviderError):
            list(provedor.bulk_solve([self._pedido_n()]))


class TestOpcoesDoDownload(unittest.TestCase):

    def test_download_liga_o_motor_da_webview(self):
        opcoes = {}
        download._motor_de_js(opcoes, None)
        self.assertEqual(opcoes["extractor_args"][motor_js.CHAVE_DOS_AJUSTES], {"ligado": ["sim"]})

    def test_o_quickjs_continua_de_reserva(self):
        pasta = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, pasta, True)
        caminho = os.path.join(pasta, "libqjs_exe.so")
        open(caminho, "wb").close()
        opcoes = {}
        download._motor_de_js(opcoes, pasta)
        self.assertEqual(opcoes["js_runtimes"], {"quickjs": {"path": caminho}})
        self.assertIn(motor_js.CHAVE_DOS_AJUSTES, opcoes["extractor_args"])


class TestClientesDeNavegador(unittest.TestCase):
    """O padrao do yt-dlp com motor de JS e anonimo e ('tv_samsung', 'visionos'): nenhum dos dois
    pede PO token, entao a credencial da WebView nao era usada. 'mweb' (recomendado pelo guia de
    PO token do yt-dlp) so entra com credencial E com a chave ligada; desligada por padrao."""

    CRED = {"visitor_data": "v", "po_token_gvs": "g" * 20, "po_token_player": "p" * 20}

    def test_desligado_por_padrao(self):
        opcoes = {}
        download._clientes_de_navegador(opcoes, self.CRED, False)
        self.assertEqual(opcoes, {})

    def test_sem_credencial_nao_mexe(self):
        opcoes = {}
        download._clientes_de_navegador(opcoes, None, True)
        self.assertEqual(opcoes, {})

    def test_so_integridade_android_sem_gvs_nao_soma_o_mweb(self):
        opcoes = {}
        download._clientes_de_navegador(
            opcoes, {"visitor_data": "v", "po_token_gvs": None, "po_token_player": None,
                     "po_token_android": "QU5EUk9JRC1UT0tFTg"}, True)
        self.assertEqual(opcoes, {})

    def test_com_credencial_e_ligado_soma_o_mweb_ao_padrao(self):
        opcoes = {"extractor_args": {"youtube": {"po_token": ["x"]}}}
        download._clientes_de_navegador(opcoes, self.CRED, True)
        self.assertEqual(opcoes["extractor_args"]["youtube"]["player_client"], ["default", "mweb"])
        self.assertEqual(opcoes["extractor_args"]["youtube"]["po_token"], ["x"])


class TestOpcoesDaMedicao(unittest.TestCase):
    """MotorJsNoAparelhoTest compara os dois motores: cada medicao tem de usar so o seu."""

    def test_webview_sem_quickjs(self):
        import medicao_do_motor_js
        opcoes = medicao_do_motor_js.opcoes_da_medicao("webview", "/nao/existe")
        self.assertEqual(opcoes["js_runtimes"], {})
        self.assertIn(motor_js.CHAVE_DOS_AJUSTES, opcoes["extractor_args"])
        self.assertIs(opcoes["cachedir"], False)

    def test_quickjs_sem_webview(self):
        import medicao_do_motor_js
        pasta = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, pasta, True)
        open(os.path.join(pasta, "libqjs_exe.so"), "wb").close()
        opcoes = medicao_do_motor_js.opcoes_da_medicao("quickjs", pasta)
        self.assertIn("quickjs", opcoes["js_runtimes"])
        self.assertNotIn(motor_js.CHAVE_DOS_AJUSTES, opcoes.get("extractor_args", {}))

    def test_quickjs_ausente_avisa(self):
        import medicao_do_motor_js
        with self.assertRaises(ValueError):
            medicao_do_motor_js.opcoes_da_medicao("quickjs", None)

    def test_facade_exporta_as_entradas_novas(self):
        import ytdown
        self.assertIn("definir_motor_js", ytdown.__all__)
        self.assertIn("medir_motor_js", ytdown.__all__)


@unittest.skipUnless(os.environ.get("YTDOWN_NETWORK_TESTS") == "1", "rede: YTDOWN_NETWORK_TESTS=1")
class TestDesafioDeVerdade(BaseDoMotor):
    """O provedor resolvendo o desafio de um player de verdade, com o node no lugar da WebView
    (os dois sao V8 com JIT). Prova o caminho Python inteiro; a WebView so o aparelho prova."""

    def test_extract_info_so_com_a_ponte(self):
        node = shutil.which("node")
        if not node:
            self.skipTest("node nao instalado")

        class MotorNode:
            def avaliar(self, script):
                with tempfile.NamedTemporaryFile("w", suffix=".js", delete=False, encoding="utf-8") as f:
                    f.write(script)
                try:
                    return subprocess.run([node, f.name], capture_output=True, text=True, timeout=60, check=True).stdout
                finally:
                    os.unlink(f.name)

        motor = MotorNode()
        motor_js.definir_motor_js(motor)
        self.assertTrue(motor_js.registrar(yt_dlp))
        opcoes = {"quiet": True, "skip_download": True, "cachedir": False, "js_runtimes": {},
                  "extractor_args": motor_js.argumentos_do_extrator(), "remote_components": {"ejs:github"}}
        with yt_dlp.YoutubeDL(opcoes) as ydl:
            info = ydl.extract_info("https://www.youtube.com/watch?v=Bdxs0g2HEmQ", download=False)
        audios = [f for f in info["formats"] if f.get("acodec") not in (None, "none") and f.get("url")]
        self.assertTrue(audios)


if __name__ == "__main__":
    unittest.main()
