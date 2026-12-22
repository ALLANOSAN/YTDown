import traceback

from helpers import _failure_payload


class ChaquopyLogger:
    """Logger do YTDown para o Logcat, com as tags filtradas no adb. Segue o protocolo de logger do yt-dlp."""

    TAGS = {
        "DEBUG": "CHAQUOPY_DEBUG",
        "DOWNLOAD": "PYTHON_DOWNLOAD",
        "FLOW": "DOWNLOAD_FLOW",
        "STORAGE": "STORAGE_DEBUG",
        "NETWORK": "NETWORK_DEBUG",
        "ERROR": "PYTHON_ERROR",
    }

    @staticmethod
    def _log(level_tag, message, category="DEBUG"):
        # O stdout do Chaquopy vai para o Logcat como 'python.stdout'; o prefixo é a tag filtrada no adb.
        print(f"{ChaquopyLogger.TAGS.get(category, 'CHAQUOPY_DEBUG')}: [{level_tag}] {message}")

    @staticmethod
    def debug(message, category="DOWNLOAD"):
        # O yt-dlp manda o progresso por debug.
        ChaquopyLogger._log("D", message, category)

    @staticmethod
    def info(message, category="FLOW"):
        ChaquopyLogger._log("I", message, category)

    @staticmethod
    def warning(message, category="DOWNLOAD"):
        ChaquopyLogger._log("W", message, category)

    @staticmethod
    def error(message, category="ERROR", exc_info=False):
        ChaquopyLogger._log("E", message, category)
        if exc_info:
            traceback.print_exc()

    @staticmethod
    def network(message):
        ChaquopyLogger._log("D", message, "NETWORK")

    @staticmethod
    def storage(message):
        ChaquopyLogger._log("D", message, "STORAGE")

    @staticmethod
    def download(message):
        ChaquopyLogger._log("D", message, "DOWNLOAD")


def log_failure(error, stage, **extra):
    """Gera o payload de falha e loga o erro."""
    ChaquopyLogger.error(f"Falha na etapa {stage}: {error}", category="FLOW", exc_info=True)
    return _failure_payload(error, stage, **extra)
