"""Apoio comum dos testes. Nao ha discovery: cada arquivo roda sozinho e acha
este modulo porque o Python poe a pasta do script (tests/) no sys.path."""
import shutil
import tempfile


class YdlDeTeste:
    """Base dos dubles do YoutubeDL: o codigo do app usa `with YoutubeDL(...) as ydl`."""

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


def pasta_temporaria(caso, prefixo=None):
    """Pasta nova apagada ao fim do teste [caso] (unittest.TestCase.addCleanup)."""
    pasta = tempfile.mkdtemp(prefix=prefixo)
    caso.addCleanup(shutil.rmtree, pasta, ignore_errors=True)
    return pasta
