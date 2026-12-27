#!/usr/bin/env python3
"""Testes de unidade do common.py. Rodam sem aparelho — o adb e substituido por fake.

Motivo de existir: os scripts fixavam "com.example.ytdown", mas o build debug
instala "com.example.ytdown.native" (applicationIdSuffix ".native"). A suite
inteira apontava para um pacote que nao existe no aparelho.
"""
import os
import sys
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import common
import check_app_state
import run_tests


class TestResolvePackage(unittest.TestCase):
    def test_prefere_o_sufixo_native_quando_os_dois_estao_instalados(self):
        instalados = "package:com.example.ytdown\npackage:com.example.ytdown.native\n"
        with mock.patch.object(common, "run_adb", return_value=(True, instalados)):
            self.assertEqual("com.example.ytdown.native", common.resolve_package("com.example.ytdown"))

    def test_cai_para_o_pacote_base_quando_so_ele_existe(self):
        with mock.patch.object(common, "run_adb", return_value=(True, "package:com.example.ytdown\n")):
            self.assertEqual("com.example.ytdown", common.resolve_package("com.example.ytdown"))

    def test_devolve_none_quando_nada_esta_instalado(self):
        with mock.patch.object(common, "run_adb", return_value=(True, "")):
            self.assertIsNone(common.resolve_package("com.example.ytdown"))

    def test_nao_confunde_pacote_de_outro_app_com_prefixo_igual(self):
        instalados = "package:com.example.ytdownloader\n"
        with mock.patch.object(common, "run_adb", return_value=(True, instalados)):
            self.assertIsNone(common.resolve_package("com.example.ytdown"))

    def test_adb_falhando_devolve_none_em_vez_de_estourar(self):
        with mock.patch.object(common, "run_adb", return_value=(False, "no devices")):
            self.assertIsNone(common.resolve_package("com.example.ytdown"))


class TestCheckPackageInstalled(unittest.TestCase):
    def test_nao_casa_por_substring(self):
        """pm list | grep casa 'ytdownloader' quando se procura 'ytdown'."""
        with mock.patch.object(common, "run_adb", return_value=(True, "package:com.example.ytdownloader\n")):
            self.assertFalse(common.check_package_installed("com.example.ytdown"))

    def test_casa_o_pacote_exato(self):
        with mock.patch.object(common, "run_adb", return_value=(True, "package:com.example.ytdown\n")):
            self.assertTrue(common.check_package_installed("com.example.ytdown"))


class TestStartAppActivity(unittest.TestCase):
    """O applicationIdSuffix muda o pacote, nao o nome da classe da Activity.

    Com "com.example.ytdown.native", a forma relativa "/.MainActivity" resolve para
    com.example.ytdown.native.MainActivity — classe que nao existe. Precisa do
    nome absoluto da Activity.
    """

    def test_usa_o_nome_absoluto_da_activity_e_nao_a_forma_relativa(self):
        capturado = {}

        def fake(cmd, timeout=30):
            capturado["cmd"] = cmd
            return True, "Starting: Intent"

        with mock.patch.object(common, "run_adb", side_effect=fake):
            common.start_app_activity("com.example.ytdown.native",
                                      "com.example.ytdown.MainActivity")

        self.assertIn("com.example.ytdown.native/com.example.ytdown.MainActivity",
                      capturado["cmd"])
        self.assertNotIn("/.com.example", capturado["cmd"])

    def test_nome_relativo_continua_funcionando_para_quem_ja_usava(self):
        capturado = {}

        def fake(cmd, timeout=30):
            capturado["cmd"] = cmd
            return True, ""

        with mock.patch.object(common, "run_adb", side_effect=fake):
            common.start_app_activity("com.exemplo.app", "MainActivity")

        self.assertIn("com.exemplo.app/.MainActivity", capturado["cmd"])

    def test_default_e_a_classe_absoluta_do_app(self):
        """Sem activity explicita, nao pode virar /.MainActivity do pacote .native.

        Esse era o bug: o default "MainActivity" gerava
        com.example.ytdown.native/.MainActivity, classe que nao existe.
        """
        capturado = {}

        def fake(cmd, timeout=30):
            capturado["cmd"] = cmd
            return True, "Starting: Intent"

        with mock.patch.object(common, "run_adb", side_effect=fake):
            self.assertTrue(common.start_app_activity("com.example.ytdown.native"))

        self.assertEqual(
            "adb shell am start -n "
            "com.example.ytdown.native/com.example.ytdown.MainActivity",
            capturado["cmd"],
        )

    def test_am_start_que_imprime_Error_nao_conta_como_sucesso(self):
        saida = "Starting: Intent { ... }\nError type 3\nError: Activity class does not exist."
        with mock.patch.object(common, "run_adb", return_value=(True, saida)):
            self.assertFalse(common.start_app_activity("com.x", "MainActivity"))


class TestGetFocusedPackage(unittest.TestCase):
    """O check de "UI visivel" usava `dumpsys window windows | grep mCurrentFocus`.

    No Android 16 o subcomando `windows` nao imprime mais mCurrentFocus: a saida
    vem vazia e o teste reprovava um app que estava em foco. `dumpsys window`
    sozinho continua imprimindo.
    """

    SAIDA_REAL = (
        "  mCurrentFocus=Window{da273a0 u0 "
        "com.example.ytdown.native/com.example.ytdown.MainActivity}\n"
        "  mFocusedApp=ActivityRecord{76241417 u0 "
        "com.example.ytdown.native/com.example.ytdown.MainActivity t8144}\n"
    )

    def test_extrai_o_pacote_da_linha_de_foco(self):
        with mock.patch.object(common, "run_adb", return_value=(True, self.SAIDA_REAL)):
            self.assertEqual("com.example.ytdown.native", common.get_focused_package())

    def test_nao_usa_o_subcomando_windows_que_quebrou_no_android_16(self):
        capturado = {}

        def fake(cmd, timeout=30):
            capturado["cmd"] = cmd
            return True, self.SAIDA_REAL

        with mock.patch.object(common, "run_adb", side_effect=fake):
            common.get_focused_package()

        self.assertNotIn("dumpsys window windows", capturado["cmd"])

    def test_devolve_none_quando_nao_ha_linha_de_foco(self):
        with mock.patch.object(common, "run_adb", return_value=(True, "")):
            self.assertIsNone(common.get_focused_package())

    def test_tela_de_bloqueio_sem_activity_nao_vira_pacote(self):
        """Sem '/' nao ha componente: NotificationShade nao e nome de pacote."""
        saida = "  mCurrentFocus=Window{abc u0 NotificationShade}\n"
        with mock.patch.object(common, "run_adb", return_value=(True, saida)):
            self.assertIsNone(common.get_focused_package())


class TestGetAppLogcat(unittest.TestCase):
    """get_logcat filtrava por nome de pacote, que o logcat nunca imprime inteiro.

    O logcat trunca o nome do processo em 15 caracteres: "com.example.ytdown.native"
    aparece como "e.ytdown.native". Filtrar pelo nome completo devolvia vazio sempre,
    e a suite reportava "No recent logs found" com o app rodando normalmente.
    Filtrar por PID e exato e imune ao truncamento.
    """

    def test_filtra_por_pid_e_nao_pelo_nome_do_pacote(self):
        comandos = []

        def fake(cmd, timeout=30):
            comandos.append(cmd)
            if "pidof" in cmd:
                return True, "8534\n"
            return True, "09-01 16:00:00.000  8534  8534 D BassCore: init ok\n"

        with mock.patch.object(common, "run_adb", side_effect=fake):
            saida = common.get_app_logcat("com.example.ytdown.native", lines=50)

        logcat = [c for c in comandos if "logcat" in c][0]
        self.assertIn("--pid=8534", logcat)
        self.assertNotIn("grep", logcat)
        self.assertIn("BassCore", saida)

    def test_app_parado_devolve_vazio_em_vez_de_estourar(self):
        with mock.patch.object(common, "run_adb", return_value=(True, "")):
            self.assertEqual("", common.get_app_logcat("com.example.ytdown.native"))

    def test_pidof_com_varios_pids_usa_o_primeiro(self):
        """Servico em processo separado faz o pidof devolver dois PIDs."""
        def fake(cmd, timeout=30):
            if "pidof" in cmd:
                return True, "8534 8600\n"
            return True, "linha"

        with mock.patch.object(common, "run_adb", side_effect=fake):
            self.assertEqual("linha", common.get_app_logcat("com.x"))


class TestDumpUiHierarchy(unittest.TestCase):
    """O check de input afirmava sobre a saida do `adb pull`, nao sobre o XML.

    `adb pull` imprime "1 file pulled..." — procurar "ytdown" ali nunca acha nada
    util, e o resultado nao dizia se a UI tinha sido lida. Ler o arquivo no
    aparelho devolve o XML de verdade.
    """

    def test_devolve_o_xml_e_nao_a_saida_do_adb_pull(self):
        xml = '<?xml version="1.0"?><hierarchy><node text="Buscar"/></hierarchy>'

        def fake(cmd, timeout=30):
            if "uiautomator dump" in cmd:
                return True, "UI hierchary dumped to: /sdcard/ui_dump.xml"
            if "cat" in cmd:
                return True, xml
            return False, ""

        with mock.patch.object(common, "run_adb", side_effect=fake):
            self.assertEqual(xml, common.dump_ui_hierarchy())

    def test_dump_que_falha_devolve_none(self):
        with mock.patch.object(common, "run_adb", return_value=(False, "erro")):
            self.assertIsNone(common.dump_ui_hierarchy())


class TestResumirChecks(unittest.TestCase):
    """Um unico check falsy reprovava a suite inteira, mesmo sendo informativo.

    `lock_screen_show_media` e preferencia do usuario e sai como "null" quando
    nunca foi tocada; "app tem log recente" depende de o app ter feito algo nos
    ultimos segundos. Nenhum dos dois diz se o app esta quebrado, mas os dois
    derrubavam o exit code e a suite reportava falha com o app saudavel.
    """

    def test_informativo_falso_nao_reprova(self):
        self.assertTrue(
            common.resumir_checks(
                obrigatorios={"abriu": True},
                informativos={"lock_screen": False},
            )
        )

    def test_obrigatorio_falso_reprova(self):
        self.assertFalse(
            common.resumir_checks(
                obrigatorios={"abriu": False},
                informativos={"lock_screen": True},
            )
        )

    def test_sem_obrigatorio_algum_nao_passa_por_vacuidade(self):
        """Suite sem nenhum check obrigatorio nao provou nada — nao pode dar verde."""
        self.assertFalse(common.resumir_checks(obrigatorios={}, informativos={"x": True}))

    def test_informativo_nao_e_rotulado_como_WARN(self, ):
        import io
        from contextlib import redirect_stdout
        buffer = io.StringIO()
        with redirect_stdout(buffer):
            common.resumir_checks(obrigatorios={"abriu": True},
                                  informativos={"lock_screen": False})
        saida = buffer.getvalue()
        self.assertIn("INFO", saida)
        self.assertNotIn("WARN", saida)


class TestCheckAppStatePacote(unittest.TestCase):
    """check_app_state usava `pm list | grep` / `ps | grep` substring.

    Casava com com.example.ytdown.native.test (o runner de instrumentacao), que
    esta instalado e em execução junto com o app — e com pacotes que só contêm
    a string como prefixo. Agora o teste compara nome exato.
    """

    def test_installed_nao_casa_com_o_runner_de_instrumentacao(self):
        with mock.patch.object(common, "run_adb",
                               return_value=(True, "package:com.example.ytdown.native.test\n")):
            self.assertFalse(check_app_state.check_app_installed())

    def test_installed_casa_o_pacote_do_app(self):
        with mock.patch.object(common, "run_adb",
                               return_value=(True, "package:com.example.ytdown.native.test\n"
                                                  f"package:{check_app_state.PACKAGE_NAME}\n")):
            self.assertTrue(check_app_state.check_app_installed())

    def test_running_usa_pidof_e_nao_ps(self):
        comandos = []

        def fake(cmd, timeout=30):
            comandos.append(cmd)
            return True, "8534\n"

        with mock.patch.object(common, "run_adb", side_effect=fake):
            self.assertTrue(check_app_state.check_app_running())

        self.assertEqual([f"adb shell pidof {check_app_state.PACKAGE_NAME}"], comandos)

    def test_running_nao_confia_no_processo_do_runner(self):
        """Só o processo com.example.ytdown.native.test existe: não é o app."""
        def fake(cmd, timeout=30):
            if "ps -A" in cmd:
                # O formato antigo: ps mostra o runner de instrumentação.
                return True, "u0_a123 8534 0 0 0 0 R ps\ncom.example.ytdown.native.test\n"
            return True, ""  # pidof não acha o pacote do app

        with mock.patch.object(common, "run_adb", side_effect=fake):
            self.assertFalse(check_app_state.check_app_running())

    def test_sdk_desconhecido_nao_vira_zero(self):
        """getprop falhando antes virava 0 e o check exigia a permissao."""
        with mock.patch.object(common, "run_adb", return_value=(False, "no devices")):
            self.assertIsNone(check_app_state._sdk_atual())

        with mock.patch.object(common, "run_adb", return_value=(True, "não é um número\n")):
            self.assertIsNone(check_app_state._sdk_atual())

    def test_sdk_desconhecido_nao_aplica_em_vez_de_reprovar(self):
        with mock.patch.object(check_app_state, "_sdk_atual", return_value=None):
            with mock.patch.object(common, "run_adb",
                                   return_value=(True, "android.permission.POST_NOTIFICATIONS: granted=false\n")):
                self.assertTrue(check_app_state.check_app_permissions())

    def test_permissao_concedida_passa(self):
        with mock.patch.object(check_app_state, "_sdk_atual", return_value=35):
            with mock.patch.object(common, "run_adb",
                                   return_value=(True, "android.permission.POST_NOTIFICATIONS: granted=true\n")):
                self.assertTrue(check_app_state.check_app_permissions())

    def test_permissao_negada_reprova(self):
        with mock.patch.object(check_app_state, "_sdk_atual", return_value=35):
            with mock.patch.object(common, "run_adb",
                                   return_value=(True, "android.permission.POST_NOTIFICATIONS: granted=false\n")):
                self.assertFalse(check_app_state.check_app_permissions())

    def test_android_12_nao_exige_notificacao(self):
        """Antes do 33 a permissao nao existe; nao pode reprovar por ela."""
        with mock.patch.object(check_app_state, "_sdk_atual", return_value=32):
            self.assertTrue(check_app_state.check_app_permissions())


class TestConcederPermissoesRuntime(unittest.TestCase):
    def test_concede_post_notifications_no_package_exato(self):
        comandos = []

        def fake(cmd, timeout=30):
            comandos.append(cmd)
            return True, "Success\n"

        with mock.patch.object(common, "run_adb", side_effect=fake):
            common.conceder_permissoes_runtime("com.example.ytdown.native", 35)

        self.assertEqual(
            ["adb shell pm grant com.example.ytdown.native android.permission.POST_NOTIFICATIONS"],
            comandos,
        )

    def test_nao_concede_antes_do_android_13(self):
        comandos = []

        def fake(cmd, timeout=30):
            comandos.append(cmd)
            return True, "Success\n"

        with mock.patch.object(common, "run_adb", side_effect=fake):
            common.conceder_permissoes_runtime("com.example.ytdown.native", "32")
        self.assertEqual([], comandos)

    def test_falha_no_grante_nao_estoura(self):
        with mock.patch.object(common, "run_adb",
                               return_value=(False, "Permission denial")):
            common.conceder_permissoes_runtime("com.example.ytdown.native", 35)


class TestPrepararSmoke(unittest.TestCase):
    """O setup do smoke tem de conceder a permissao ANTES de abrir o app.

    Reinstalar apaga a concessao; se a ordem ou a chamada sumirem, o check de
    permissoes volta a reprovar app saudavel.
    """

    def test_concede_antes_de_abrir_e_com_o_package_resolvido(self):
        chamadas = []

        def fake_conceder(package, sdk):
            chamadas.append(("conceder", package, sdk))

        def fake_abrir():
            chamadas.append(("abrir",))

        with mock.patch.object(run_tests.common, "conceder_permissoes_runtime",
                               side_effect=fake_conceder), \
                mock.patch.object(run_tests, "garantir_app_aberto",
                                  side_effect=fake_abrir):
            run_tests.preparar_smoke({"sdk_version": "35"})

        self.assertEqual(
            [("conceder", run_tests.PACKAGE_NAME, "35"), ("abrir",)],
            chamadas,
        )

    def test_passa_o_sdk_do_aparelho_para_o_helper(self):
        with mock.patch.object(run_tests.common, "conceder_permissoes_runtime") as conceder, \
                mock.patch.object(run_tests, "garantir_app_aberto"):
            run_tests.preparar_smoke({"sdk_version": "33"})
        conceder.assert_called_once_with(run_tests.PACKAGE_NAME, "33")


if __name__ == "__main__":
    unittest.main(verbosity=2)
