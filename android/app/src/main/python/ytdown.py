"""Fachada que o Kotlin chama via Chaquopy; a lógica fica nos módulos auxiliares."""

import json

from download import download_video
from fetch import fetch_video_info
from metadata import rewrite_file_metadata
from runtime import check_yt_dlp_update, update_yt_dlp_if_needed
from availability import check_availability
from motor_js import definir_motor_js
from medicao_do_motor_js import medir_motor_js
from innertube import diagnostico_do_caminho_rapido

__all__ = [
    "download_video",
    "fetch_video_info",
    "rewrite_file_metadata",
    "check_yt_dlp_update",
    "update_yt_dlp_if_needed",
    "check_availability",
    "definir_motor_js",
    "medir_motor_js",
    "diagnostico_busca",
]


def diagnostico_busca():
    """Diagnóstico do último buscar_info: cliente, tentativas, recusas e bot-check."""
    return json.dumps(diagnostico_do_caminho_rapido())
