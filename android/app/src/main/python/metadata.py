import importlib
import json
import os
import re
from helpers import (
    _failure_payload,
    _download_thumbnail_bytes,
    _guess_image_mime,
)

# mkv/opus/ogg/flac/wav já baixaram com as tags nativas intactas; este
# gravador só escreve mp3/m4a. Marcar isso como falha derrubava um download
# que de fato terminou (DownloadEngine trata success=false como item failed).
_NAO_SUPORTADO = {
    "success": True,
    "tags_injected": False,
    "skipped": True,
    "motivo": "Formato sem gravação de tags no Python (só mp3/m4a); arquivo mantido como veio",
}
_CAMPOS = ("title", "artist", "album", "track_number", "disc_number", "year")


def _import_mutagen_submodule(name):
    return importlib.import_module(name)


def _alvo(filepath, fileobj):
    return fileobj if fileobj is not None else filepath


def _salvar_mp4(audio, fileobj):
    if fileobj is not None:
        audio.save(fileobj)
    else:
        audio.save()


def _gravar_pela_extensao(filepath, *campos, **kwargs):
    lower = filepath.lower()
    if lower.endswith(".mp3"):
        return _write_mp3_id3_tags(filepath, *campos, **kwargs)
    if lower.endswith((".m4a", ".mp4")):
        return _write_mp4_m4a_tags(filepath, *campos, **kwargs)
    return json.dumps(_NAO_SUPORTADO)


def _force_metadata_with_mutagen(
    filepath, title, artist, album, thumbnail_url=None, lyrics=None,
    year=None, track_number=None, disc_number=None
):
    """Grava as tags com o gravador da extensão, mesmo se o arquivo já tiver."""
    return _gravar_pela_extensao(filepath, title, artist, album, thumbnail_url, lyrics, year, track_number, disc_number)


def rewrite_file_metadata(
    filepath, title=None, artist=None, album=None, artwork_url=None, lyrics=None,
    year=None, track_number=None, disc_number=None, fileobj=None
):
    """
    Grava as tags. Com `fileobj` (aberto em r+b) o Mutagen grava nele e
    `filepath` so diz o formato pela extensao — ver rewrite_file_metadata_fd.
    """
    try:
        return _gravar_pela_extensao(
            filepath, title, artist, album, artwork_url, lyrics, year, track_number, disc_number, fileobj=fileobj
        )
    except Exception as e:
        return json.dumps(_failure_payload(str(e), stage="rewrite_file_metadata"))


def _write_mp3_id3_tags(
    filepath, title, artist, album, thumbnail_url=None, lyrics=None,
    year=None, track_number=None, disc_number=None, fileobj=None
):
    alvo = _alvo(filepath, fileobj)
    id3 = _import_mutagen_submodule("mutagen.id3")

    def frame(nome, texto, **extra):
        return getattr(id3, nome)(encoding=3, text=texto, **extra)

    try:
        tags = id3.ID3(alvo)
    except id3.ID3UnsupportedVersionError:
        # Header ID3v2.0 (nunca suportado) em download corrompido: tira o header e
        # preserva o áudio, senão o save() abaixo releria o header e falharia.
        _remover_cabecalho_id3(filepath, fileobj)
        tags = id3.ID3()
    except id3.ID3NoHeaderError:
        tags = id3.ID3()

    # APIC/USLT ficam de fora: None é "não mexi", não "apague". Apagar destruía a
    # capa em todo rewrite sem artwork (Reparar Tags, renomear em lote).
    # TIT2/TALB também: str(None) gravava o literal "None" e success=true.
    # TPE2 é o artista do álbum: None não pode cair para o TPE1, senão o player
    # agrupa a faixa pelo artista do álbum (não o artista da faixa).
    if artist is not None:
        artista = str(artist).strip()
        for frame_id in ("TPE1", "TPE2"):
            tags.delall(frame_id)
            if artista:
                tags.add(frame(frame_id, artista))
    if title is not None:
        tags.delall("TIT2")
        tags.add(frame("TIT2", str(title)))
    if album is not None:
        tags.delall("TALB")
        tags.add(frame("TALB", str(album)))
    tags.add(frame("COMM", "YTDown", lang="por", desc="source"))
    if year:
        tags.add(frame("TDRC", str(year)))

    # Mesmo contrato do MP4: None = não mexi; "" = apagar o número antigo
    # (álbum trocado sem número conhecido não pode herdar a faixa de outro).
    for frame_id, valor in (("TRCK", track_number), ("TPOS", disc_number)):
        if valor is not None:
            tags.delall(frame_id)
            if str(valor).strip():
                tags.add(frame(frame_id, str(valor)))

    if lyrics:
        tags.delall("USLT")
        tags.add(frame("USLT", str(lyrics), lang="por", desc="Lyrics"))

    image_data = _download_thumbnail_bytes(thumbnail_url)
    if image_data:
        tags.delall("APIC")
        tags.add(id3.APIC(
            encoding=3, mime=_guess_image_mime(thumbnail_url, image_data),
            type=3, desc="Cover", data=image_data,
        ))

    tags.save(alvo, v2_version=3)
    return json.dumps({"success": True})


def _remover_cabecalho_id3(filepath, fileobj=None):
    """Tira o header ID3 (10 bytes + tamanho syncsafe) e deixa so o audio."""
    if fileobj is None:
        with open(filepath, "r+b") as f:
            return _remover_cabecalho_id3(filepath, f)
    fileobj.seek(0)
    size = 0
    for b in fileobj.read(10)[6:10]:
        size = (size << 7) | b
    fileobj.seek(10 + size)
    audio = fileobj.read()
    fileobj.seek(0)
    fileobj.write(audio)
    fileobj.truncate()
    fileobj.seek(0)


def _texto_da_tag(valor):
    return "" if valor is None else str(valor).strip()


def _completar_mp4(filepath, fileobj, year, track_number, disc_number):
    audio = _import_mutagen_submodule("mutagen.mp4").MP4(_alvo(filepath, fileobj))
    if audio.tags is None:
        audio.add_tags()
    tags = audio.tags
    novos = {}
    artista = (tags.get("\xa9ART") or [""])[0].strip()
    if artista and not (tags.get("aART") or [""])[0].strip():
        novos["aART"] = [artista]
    ano = _texto_da_tag(year)
    if ano and not _texto_da_tag((tags.get("\xa9day") or [""])[0]):
        novos["\xa9day"] = [ano]
    for chave, bruto in (("trkn", track_number), ("disk", disc_number)):
        numero = _parse_mp4_number(bruto)
        atual = (tags.get(chave) or [(0, 0)])[0]
        if numero and not (atual and atual[0]):
            novos[chave] = [(numero, 0)]
    if novos:
        tags.update(novos)
        _salvar_mp4(audio, fileobj)
    return bool(novos)


def _completar_mp3(filepath, year, track_number, disc_number):
    id3 = _import_mutagen_submodule("mutagen.id3")
    try:
        tags = id3.ID3(filepath)
    except id3.ID3NoHeaderError:
        return False
    mudou = False
    artista = str(tags.get("TPE1", "")).strip()
    if artista and not str(tags.get("TPE2", "")).strip():
        tags.delall("TPE2")
        tags.add(id3.TPE2(encoding=3, text=artista))
        mudou = True
    for frame, bruto in (("TDRC", year), ("TRCK", track_number), ("TPOS", disc_number)):
        valor = _texto_da_tag(bruto)
        if valor and not str(tags.get(frame, "")).strip():
            tags.add(getattr(id3, frame)(encoding=3, text=valor))
            mudou = True
    if mudou:
        tags.save(filepath, v2_version=3)
    return mudou


def completar_artista_do_album(filepath, fileobj=None, year=None, track_number=None, disc_number=None):
    """
    Preenche so o que esta VAZIO: artista do album (MP4 aART / ID3 TPE2, a partir
    do artista da faixa) e, quando informados, ano, faixa e disco.

    275 faixas tinham ©ART certo e aART vazio (escritor antigo); como o album ja
    estava certo, o Reparar Tags as pulava e o player partia o disco. O mesmo com
    ano e faixa ("Let Me Fight", Leviticus, ficava sem os dois).
    """
    try:
        lower = filepath.lower()
        if lower.endswith((".m4a", ".mp4")):
            mudou = _completar_mp4(filepath, fileobj, year, track_number, disc_number)
        elif lower.endswith(".mp3"):
            mudou = _completar_mp3(filepath, year, track_number, disc_number)
        else:
            return json.dumps(_NAO_SUPORTADO)
        return json.dumps({"success": True, "changed": mudou})
    except Exception as e:
        return json.dumps(_failure_payload(str(e), stage="completar_artista_do_album"))


_LEADING_DIGITS_RE = re.compile(r"\d+")
# trkn/disk do MP4 são pares de uint16 — acima disso o mutagen recusa a tag
# com "invalid numeric pair" e leva a gravação inteira junto.
_MP4_NUMBER_MAX = 65535


def _parse_mp4_number(value):
    """
    O MusicBrainz devolve "B1" (lado do vinil) e "5/12": int() direto estourava e
    o arquivo ficava sem nenhuma tag. Devolve o primeiro número que cabe no campo,
    ou None (dígitos demais também: int() levanta acima de 4300).
    """
    match = None if value is None else _LEADING_DIGITS_RE.search(str(value))
    if not match or len(match.group()) > len(str(_MP4_NUMBER_MAX)):
        return None
    number = int(match.group())
    return number if number <= _MP4_NUMBER_MAX else None


def _write_mp4_m4a_tags(
    filepath, title, artist, album, thumbnail_url=None, lyrics=None,
    year=None, track_number=None, disc_number=None, fileobj=None
):
    """Grava ©nam, ©ART/aART, ©alb, ©day, trkn, disk, ©lyr e covr com mutagen.mp4."""
    mp4 = _import_mutagen_submodule("mutagen.mp4")
    # Sem fallback para MP4() vazio: o save() estourava "Missing filename or
    # fileobj argument" e escondia o erro real (arquivo inexistente, container).
    audio = mp4.MP4(_alvo(filepath, fileobj))

    if title is not None:
        audio["©nam"] = [str(title)]
    if album is not None:
        audio["©alb"] = [str(album)]

    # None = "não mexi" (não pop nem escreve); vazio apaga. str(None) gravava
    # o literal "None". Sem isso, um rewrite sem artista reescrevia ©ART com o
    # aART de outro álbum e podia apagar o aART que não vinha em ©ART.
    if artist is not None:
        artista = str(artist).strip()
        if artista:
            audio["©ART"] = [artista]
            audio["aART"] = [artista]
        else:
            audio.pop("©ART", None)
            audio.pop("aART", None)
    if year:
        audio["©day"] = [str(year)]

    # None = "não mexi"; valor irrepresentável (ex: "A") remove a tag em vez de
    # manter um número antigo errado — e nunca falha o write.
    for key, raw in (("trkn", track_number), ("disk", disc_number)):
        if raw is None:
            continue
        parsed = _parse_mp4_number(raw)
        if parsed is None:
            audio.pop(key, None)
        else:
            audio[key] = [(parsed, 0)]  # tupla (número, total)

    if lyrics:
        audio["©lyr"] = [str(lyrics)]

    image_data = _download_thumbnail_bytes(thumbnail_url)
    if image_data:
        jpeg = _guess_image_mime(thumbnail_url, image_data) == "image/jpeg"
        fmt = mp4.MP4Cover.FORMAT_JPEG if jpeg else mp4.MP4Cover.FORMAT_PNG
        audio["covr"] = [mp4.MP4Cover(image_data, imageformat=fmt)]

    _salvar_mp4(audio, fileobj)
    return json.dumps({"success": True})


_FORMATOS_RE = r"mp3|m4a|aac|ogg|opus|wav|flac|webm|mp4"
_UNIDADES_RE = r"k|kb|kbps|kbit"
_JUNK_TOKEN_RE = re.compile(
    rf"^(?:{_FORMATOS_RE}|\d{{2,4}}(?:{_UNIDADES_RE})?|{_UNIDADES_RE}|bps)$", re.IGNORECASE
)
# Pelo menos um token precisa ser "forte" (formato ou bitrate com unidade),
# senão "(2011)" seria confundido com lixo e o ano do título sumiria.
_STRONG_JUNK_TOKEN_RE = re.compile(
    rf"^(?:{_FORMATOS_RE}|\d{{2,4}}(?:{_UNIDADES_RE})|{_UNIDADES_RE}|bps)$", re.IGNORECASE
)
_BRACKET_GROUP_RE = re.compile(r"[(\[]([^)\]]*)[)\]]")
# "01. ", "3 - ", "02) " — numeração com pontuação é sempre faixa
_PUNCTUATED_TRACK_RE = re.compile(r"^\d{1,3}\s*[.\-_)]+\s*")
# "02 " — número com zero à esquerda é faixa; "50 Ways" e "99 Problems" não são
_PADDED_TRACK_RE = re.compile(r"^0\d{0,2}\s+")
_PADROES_DE_NOME = (
    r"^(?P<artist>.+?)\s*-\s*(?P<album>.+?)\s*-\s*(?P<title>.+)$",
    r"^(?P<artist>.+?)\s*-\s*(?P<title>.+)$",
    r"^(?P<artist>.+?)\s*–\s*(?P<title>.+)$",  # En dash
    r"^(?P<artist>.+?)\s*_\s*(?P<title>.+)$",
)


def _strip_filename_junk(name):
    """Tira numeração e sufixos de ripper: "02 Get Back To The Bible(m4a 128k)" -> "Get Back To The Bible"."""

    def _drop_if_junk(match):
        tokens = [t for t in re.split(r"[\s,._-]+", match.group(1)) if t]
        is_junk = (
            bool(tokens)
            and all(_JUNK_TOKEN_RE.match(t) for t in tokens)
            and any(_STRONG_JUNK_TOKEN_RE.match(t) for t in tokens)
        )
        return "" if is_junk else match.group(0)

    cleaned = _BRACKET_GROUP_RE.sub(_drop_if_junk, name)
    cleaned = _PUNCTUATED_TRACK_RE.sub("", cleaned, count=1)
    cleaned = _PADDED_TRACK_RE.sub("", cleaned, count=1)
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    return cleaned or name.strip()


def extract_metadata_from_filename(filename):
    """Artista e título do nome: "Artist - Title", "Artist - Album - Title", "01 - Artist - Title"."""
    try:
        name = _strip_filename_junk(os.path.splitext(filename)[0])
        for pattern in _PADROES_DE_NOME:
            match = re.match(pattern, name)
            if match:
                return json.dumps(match.groupdict())
        # Artista vazio = "não sei", nunca um sentinela: "Unknown" vira
        # `artist:"Unknown"` na query do MusicBrainz e zera o enrichment.
        return json.dumps({"artist": "", "title": name})
    except Exception:
        return json.dumps({"artist": "", "title": filename})


def embed_album_art(audio_path, cover_path):
    """Embute a capa: ID3 APIC (MP3), MP4Cover (M4A) e Picture (FLAC)."""
    try:
        from mutagen.id3 import ID3, APIC
        from mutagen.mp4 import MP4, MP4Cover
        from mutagen.flac import FLAC, Picture

        with open(cover_path, "rb") as f:
            image_data = f.read()

        # O formato vem dos bytes, não da extensão: .jpg com dados PNG ainda é PNG.
        png = image_data.startswith(b"\x89PNG\r\n\x1a\n")
        mime = "image/png" if png else "image/jpeg"
        lower = audio_path.lower()

        if lower.endswith(".mp3"):
            try:
                audio = ID3(audio_path)
            except Exception:
                audio = ID3()
            # Tira todas as capas anteriores para o arquivo não crescer a cada embed.
            audio.delall("APIC")
            audio.add(APIC(encoding=3, mime=mime, type=3, desc="Cover", data=image_data))
            audio.save(audio_path)
        elif lower.endswith(".m4a"):
            audio = MP4(audio_path)
            fmt = MP4Cover.FORMAT_PNG if png else MP4Cover.FORMAT_JPEG
            audio["covr"] = [MP4Cover(image_data, imageformat=fmt)]
            audio.save()
        elif lower.endswith(".flac"):
            audio = FLAC(audio_path)
            audio.clear_pictures()
            pic = Picture()
            pic.type, pic.mime, pic.data = 3, mime, image_data
            audio.add_picture(pic)
            audio.save()
        else:
            # Reportar sucesso aqui fazia o chamador achar que a capa entrou no
            # arquivo quando ela seguiu só no cache, sem aparecer nem no log.
            return json.dumps({
                "success": False,
                "error": f"Formato sem suporte a capa: {audio_path.rsplit('.', 1)[-1]}",
            })
        return json.dumps({"success": True})
    except Exception as e:
        return json.dumps({"success": False, "error": str(e)})


def extract_embedded_artwork(audio_path, output_path):
    """Extrai a capa embutida (MP3, M4A ou FLAC) para output_path."""
    try:
        lower = audio_path.lower()
        if lower.endswith(".mp3"):
            from mutagen.id3 import ID3
            capas, erro = [f.data for f in ID3(audio_path).getall("APIC")], "No APIC frame"
        elif lower.endswith((".m4a", ".mp4")):
            from mutagen.mp4 import MP4
            capas, erro = MP4(audio_path).get("covr"), "No covr tag"
        elif lower.endswith(".flac"):
            from mutagen.flac import FLAC
            capas, erro = [p.data for p in FLAC(audio_path).pictures], "No pictures"
        else:
            return json.dumps({"success": False, "error": "Unsupported format"})
        if not capas:
            return json.dumps({"success": False, "error": erro})
        with open(output_path, "wb") as f:
            f.write(capas[0])
        return json.dumps({"success": True})
    except Exception as e:
        return json.dumps({"success": False, "error": str(e)})


def _leitura(has_artwork=False, vazio="", **campos):
    dados = {campo: campos.get(campo, vazio) for campo in _CAMPOS}
    return json.dumps({"success": True, **dados, "has_artwork": bool(has_artwork)})


def _ler_mp3(alvo):
    id3 = _import_mutagen_submodule("mutagen.id3")
    try:
        tags = id3.ID3(alvo)
    except (id3.ID3NoHeaderError, id3.ID3UnsupportedVersionError):
        return _leitura(vazio=None)
    frames = ("TIT2", "TPE1", "TALB", "TRCK", "TPOS", "TDRC")
    # A chave do frame é "APIC:Cover" (id + desc): `"APIC" in tags` é sempre
    # False. getall() casa pelo id do frame.
    return _leitura(tags.getall("APIC"), **{c: str(tags.get(f, "")) for c, f in zip(_CAMPOS, frames)})


def _ler_com(classe, alvo, chaves, tem_capa):
    """Leitura de MP4/FLAC: tags de lista; trkn/disk do MP4 são tuplas (número, total)."""
    try:
        audio = classe(alvo)
    except Exception:
        return _leitura()
    campos = {}
    for campo, chave in zip(_CAMPOS, chaves):
        if chave in ("trkn", "disk"):
            par = audio.get(chave, [("", "")])[0]
            campos[campo] = str(par[0]) if isinstance(par, tuple) and par[0] else ""
        else:
            valor = audio.get(chave, [""])[0]
            campos[campo] = str(valor) if valor else ""
    return _leitura(tem_capa(audio), **campos)


def read_file_metadata(filepath, fileobj=None):
    """
    Lê title, artist, album, track_number, disc_number, year e has_artwork; sem
    tags, textos vazios. Com `fileobj` lê dele e `filepath` só diz o formato.
    """
    alvo = _alvo(filepath, fileobj)
    try:
        lower = filepath.lower()
        if lower.endswith(".mp3"):
            return _ler_mp3(alvo)
        if lower.endswith((".m4a", ".mp4")):
            mp4 = _import_mutagen_submodule("mutagen.mp4")
            return _ler_com(
                mp4.MP4, alvo, ("©nam", "©ART", "©alb", "trkn", "disk", "©day"), lambda a: "covr" in a
            )
        if lower.endswith(".flac"):
            flac = _import_mutagen_submodule("mutagen.flac")
            return _ler_com(
                flac.FLAC, alvo, ("title", "artist", "album", "tracknumber", "discnumber", "date"),
                lambda a: len(a.pictures) > 0,
            )
        return _leitura()
    except Exception as e:
        return json.dumps(_failure_payload(str(e), stage="read_file_metadata"))


def _com_descritor(fd, modo, stage, bloco):
    """
    Roda `bloco` com um arquivo Python sobre uma cópia (dup) do descritor, sem
    fechá-lo: ele é de quem o abriu (o ContentResolver). O dup divide a posição
    com o original, por isso ela é devolvida no fim. Erro vira payload de `stage`.
    """
    try:
        posicao = os.lseek(fd, 0, os.SEEK_CUR)
        try:
            with os.fdopen(os.dup(fd), modo) as f:
                return bloco(f)
        finally:
            os.lseek(fd, posicao, os.SEEK_SET)
    except Exception as e:
        return json.dumps(_failure_payload(str(e), stage=stage))


def _recusa_mp3(filename, stage):
    """
    O Mutagen grava ID3 num arquivo aberto com outra política de padding: a tag
    não encolhe (213 KB contra 12 KB num teste). Quem chama usa o caminho com cópia.
    """
    if not filename.lower().endswith(".mp3"):
        return None
    return json.dumps(_failure_payload("mp3 nao e gravado pelo descritor; use o caminho com copia", stage=stage))


def read_file_metadata_fd(fd, filename):
    """
    read_file_metadata sobre um descritor já aberto, sem copiar o arquivo.
    Reabrir /proc/self/fd/N dá "Permission denied" (scoped storage); medido no
    aparelho, a cópia de ida e volta era 90-95% do tempo. `filename` só diz o formato.
    """
    return _com_descritor(
        fd, "rb", "read_file_metadata_fd", lambda f: read_file_metadata(filename, fileobj=f)
    )


def completar_artista_do_album_fd(fd, filename, year=None, track_number=None, disc_number=None):
    """
    completar_artista_do_album sobre um descritor r+w. Roda em toda faixa que o
    Reparar Tags pula (~650 por rodada), que antes copiava o arquivo duas vezes.
    """
    stage = "completar_artista_do_album_fd"
    return _recusa_mp3(filename, stage) or _com_descritor(fd, "r+b", stage, lambda f: completar_artista_do_album(
        filename, fileobj=f, year=year, track_number=track_number, disc_number=disc_number,
    ))


def rewrite_file_metadata_fd(
    fd, filename, title=None, artist=None, album=None, artwork_url=None, lyrics=None,
    year=None, track_number=None, disc_number=None
):
    """rewrite_file_metadata sobre um descritor r+w. Só m4a/mp4: mp3 é recusado sem tocar no arquivo."""
    stage = "rewrite_file_metadata_fd"
    return _recusa_mp3(filename, stage) or _com_descritor(fd, "r+b", stage, lambda f: rewrite_file_metadata(
        filename, title, artist, album, artwork_url, lyrics, year, track_number, disc_number, fileobj=f,
    ))
