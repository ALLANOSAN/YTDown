"""Apoio comum dos testes. Nao ha discovery: cada arquivo roda sozinho e acha
este modulo porque o Python poe a pasta do script (tests/) no sys.path."""


class YdlDeTeste:
    """Base dos dubles do YoutubeDL: o codigo do app usa `with YoutubeDL(...) as ydl`."""

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False
