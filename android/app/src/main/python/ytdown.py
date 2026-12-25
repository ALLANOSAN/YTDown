"""Fachada que o Kotlin chama via Chaquopy; a lógica fica nos módulos auxiliares."""

from download import download_video
from fetch import fetch_video_info
from metadata import rewrite_file_metadata
from runtime import check_yt_dlp_update, update_yt_dlp_if_needed
from availability import check_availability
from motor_js import definir_motor_js
from medicao_do_motor_js import medir_motor_js

__all__ = [
    "download_video",
    "fetch_video_info",
    "rewrite_file_metadata",
    "check_yt_dlp_update",
    "update_yt_dlp_if_needed",
    "check_availability",
    "definir_motor_js",
    "medir_motor_js",
]
