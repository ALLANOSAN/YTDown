"""Filtro de indisponiveis antes do enfileiramento (estilo Snaptube).

Contexto: a fila recebia videos indisponiveis (privados/excluidos/bloqueados)
e eles so falhavam no worker, 1 a 1, na etapa extract_info — com mensagem
generica. O probe abaixo verifica disponibilidade com extract_info rapido
(process=False, sem download, ~1s) ANTES de agendar.

Fontes independentes de verdade usadas aqui (nao recomputadas do codigo):
- URLs reais observadas no banco do aparelho em 29/09/2026:
  indisponiveis -> m-oPpqsUBQU, 9eT8H1tRM24 (DownloadError "This video is
  not available", ~0.8s); disponivel -> HP_o5b7uENk (ok em ~1.0s).
- Testes com rede seguem o precedente de tests/test_playlist_network.py:
  pulam sozinhos sem YTDOWN_NETWORK_TESTS=1.
"""
import json
import os
import sys
import threading
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import ytdown
from tests.apoio import YdlDeTeste

# Observado ao vivo via yt-dlp 2026.08.19 (logcat + roda local, 29/09/2026).
URL_INDISPONIVEL_1 = "https://www.youtube.com/watch?v=m-oPpqsUBQU"
URL_INDISPONIVEL_2 = "https://www.youtube.com/watch?v=9eT8H1tRM24"
URL_DISPONIVEL = "https://www.youtube.com/watch?v=HP_o5b7uENk"

MENSAGEM_YTDLP_INDISPONIVEL = (
    "ERROR: [youtube] m-oPpqsUBQU: This video is not available"
)


class FakeYdl(YdlDeTeste):
    """Duble minimo do YoutubeDL: so o que o probe usa."""

    def __init__(self, comportamento):
        # comportamento: dict url -> ("ok", title) | ("erro", mensagem)
        self._comportamento = comportamento
        self.chamadas = []

    def extract_info(self, url, download=False, process=False):
        self.chamadas.append((url, download, process))
        modo, valor = self._comportamento.get(url, ("ok", "Titulo Qualquer"))
        if modo == "erro":
            raise FakeDownloadError(valor)
        return {"id": "abc123", "title": valor}


class FakeDownloadError(Exception):
    pass


def fabrica_fake(comportamento):
    fake = FakeYdl(comportamento)

    def _fabrica(app_files_dir=None):
        return fake

    return _fabrica, fake


def _checar(urls, **kw):
    """check_availability com a lista em JSON, como o Kotlin manda; devolve o payload lido."""
    from availability import check_availability

    return json.loads(check_availability(json.dumps(urls), **kw))


class TestContratoCheckAvailability(unittest.TestCase):
    def test_fachada_expoe_check_availability(self):
        self.assertIn("check_availability", ytdown.__all__)
        self.assertTrue(callable(ytdown.check_availability))


class TestProbeOffline(unittest.TestCase):
    def test_video_indisponivel_nao_e_agendavel(self):
        fabrica, fake = fabrica_fake({URL_INDISPONIVEL_1: ("erro", MENSAGEM_YTDLP_INDISPONIVEL)})
        saida = _checar([URL_INDISPONIVEL_1], _ydl_factory=fabrica)
        self.assertTrue(saida["success"])
        (resultado,) = saida["data"]["results"]
        self.assertEqual(resultado["url"], URL_INDISPONIVEL_1)
        self.assertFalse(resultado["available"])
        self.assertIn("indispon", resultado["reason"].lower())
        # Probe nao baixa nada: process=False, download=False.
        self.assertEqual(fake.chamadas, [(URL_INDISPONIVEL_1, False, False)])

    def test_video_disponivel_passar(self):
        fabrica, _ = fabrica_fake({URL_DISPONIVEL: ("ok", "Algum Titulo")})
        saida = _checar([URL_DISPONIVEL], _ydl_factory=fabrica)
        (resultado,) = saida["data"]["results"]
        self.assertTrue(resultado["available"])
        self.assertIsNone(resultado["reason"])

    def test_erro_transiente_nao_descarta_o_video(self):
        # Regra de seguranca: so pula o que e DEFINITIVAMENTE indisponivel.
        # Timeout/rede falhando nao pode sumir com video bom da fila.
        fabrica, _ = fabrica_fake({URL_DISPONIVEL: ("erro", "URLError: <urlopen error timed out>")})
        saida = _checar([URL_DISPONIVEL], _ydl_factory=fabrica)
        (resultado,) = saida["data"]["results"]
        self.assertTrue(resultado["available"])

    def test_bot_check_nao_descarta_o_video(self):
        # 24/12/2026, no aparelho: o IP da casa marcado fez o yt-dlp responder isto para os
        # 10 videos de um album, e todos foram descartados antes da fila. O download tem o
        # caminho rapido e o PO token, que passam desse bloqueio: o probe nao decide.
        mensagem = ("ERROR: [youtube] Bdxs0g2HEmQ: Sign in to confirm you’re not a bot. "
                    "This helps protect our community. Use --cookies-from-browser or --cookies")
        fabrica, _ = fabrica_fake({URL_DISPONIVEL: ("erro", mensagem)})
        (resultado,) = _checar([URL_DISPONIVEL], _ydl_factory=fabrica)["data"]["results"]
        self.assertTrue(resultado["available"])
        self.assertIsNone(resultado["reason"])

    def test_lista_vazia_ok_vazia(self):
        fabrica, fake = fabrica_fake({})
        saida = _checar([], _ydl_factory=fabrica)
        self.assertTrue(saida["success"])
        self.assertEqual(saida["data"]["results"], [])
        self.assertEqual(fake.chamadas, [])

    def test_falha_na_fabrica_retorna_payload_de_falha(self):
        def fabrica_quebrada(app_files_dir=None):
            raise RuntimeError("sem python?")

        saida = _checar([URL_DISPONIVEL], _ydl_factory=fabrica_quebrada)
        self.assertFalse(saida["success"])
        self.assertIn("stage", saida)


class YdlLento(YdlDeTeste):
    """Duble que demora [atraso] s por URL e mede quantas sondagens rodam ao mesmo tempo."""

    def __init__(self, placar, atrasos):
        self._placar = placar
        self._atrasos = atrasos

    def extract_info(self, url, download=False, process=False):
        with self._placar["trava"]:
            self._placar["agora"] += 1
            self._placar["pico"] = max(self._placar["pico"], self._placar["agora"])
        try:
            time.sleep(self._atrasos.get(url, 0.3))
            if "indisponivel" in url:
                raise FakeDownloadError("ERROR: [youtube] x: This video is not available")
            return {"id": url}
        finally:
            with self._placar["trava"]:
                self._placar["agora"] -= 1


def fabrica_lenta(atrasos=None):
    """Fabrica que cria UMA instancia nova por chamada (YoutubeDL nao e thread-safe)."""
    placar = {"trava": threading.Lock(), "agora": 0, "pico": 0, "instancias": []}

    def _fabrica(app_files_dir=None):
        ydl = YdlLento(placar, atrasos or {})
        with placar["trava"]:
            placar["instancias"].append(ydl)
        return ydl

    return _fabrica, placar


class TestProbeEmParalelo(unittest.TestCase):
    """Medido no aparelho em 24/12/2026: ~0,6 s por video, um por vez = ~6 s num album de 10."""

    def test_dez_videos_levam_o_tempo_de_poucas_chamadas(self):
        urls = [f"https://www.youtube.com/watch?v=v{i}" for i in range(10)]
        fabrica, placar = fabrica_lenta()
        inicio = time.monotonic()
        saida = _checar(urls, _ydl_factory=fabrica)
        decorrido = time.monotonic() - inicio
        self.assertTrue(saida["success"])
        self.assertGreater(placar["pico"], 1)
        # Serial daria 10 x 0,3 = 3 s; com 8 trabalhadores sao 2 levas (~0,6 s).
        self.assertLess(decorrido, 1.2)

    def test_concorrencia_tem_teto(self):
        urls = [f"https://www.youtube.com/watch?v=v{i}" for i in range(20)]
        fabrica, placar = fabrica_lenta({u: 0.05 for u in urls})
        _checar(urls, _ydl_factory=fabrica)
        self.assertLessEqual(placar["pico"], 8)

    def test_ordem_dos_resultados_e_a_da_entrada(self):
        # O primeiro termina por ultimo: a resposta ainda vem na ordem pedida.
        urls = [f"https://www.youtube.com/watch?v=v{i}" for i in range(6)]
        atrasos = {u: 0.05 * (len(urls) - i) for i, u in enumerate(urls)}
        fabrica, _ = fabrica_lenta(atrasos)
        saida = _checar(urls, _ydl_factory=fabrica)
        self.assertEqual([r["url"] for r in saida["data"]["results"]], urls)

    def test_uma_instancia_do_youtubedl_por_video(self):
        urls = [f"https://www.youtube.com/watch?v=v{i}" for i in range(5)]
        fabrica, placar = fabrica_lenta({u: 0.01 for u in urls})
        _checar(urls, _ydl_factory=fabrica)
        self.assertEqual(len({id(y) for y in placar["instancias"]}), len(urls))

    def test_indisponivel_no_meio_do_lote_continua_marcado(self):
        urls = ["https://www.youtube.com/watch?v=ok1", "https://www.youtube.com/watch?v=indisponivel", "https://www.youtube.com/watch?v=ok2"]
        fabrica, _ = fabrica_lenta({u: 0.01 for u in urls})
        saida = _checar(urls, _ydl_factory=fabrica)
        self.assertEqual([r["available"] for r in saida["data"]["results"]], [True, False, True])
        self.assertEqual(saida["data"]["results"][1]["reason"], "Vídeo indisponível")


@unittest.skipUnless(
    os.environ.get("YTDOWN_NETWORK_TESTS") == "1",
    "teste de rede real (precedente: test_playlist_network.py)",
)
class TestProbeRedeReal(unittest.TestCase):
    def test_indisponiveis_reais_sao_rejeitados(self):
        saida = _checar([URL_INDISPONIVEL_1, URL_INDISPONIVEL_2])
        self.assertTrue(saida["success"])
        for resultado in saida["data"]["results"]:
            with self.subTest(url=resultado["url"]):
                self.assertFalse(resultado["available"])
                self.assertIn("indispon", resultado["reason"].lower())

    def test_disponivel_real_passa(self):
        saida = _checar([URL_DISPONIVEL])
        (resultado,) = saida["data"]["results"]
        self.assertTrue(resultado["available"])


if __name__ == "__main__":
    unittest.main()
