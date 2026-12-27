package com.example.ytdown.core.business

import com.chaquo.python.Python
import com.example.ytdown.PythonBridge
import com.example.ytdown.core.domain.*
import com.example.ytdown.core.infrastructure.BinaryOrchestrator
import com.example.ytdown.core.infrastructure.PythonEnvironment
import com.example.ytdown.core.youtube.MotorJsDaWebView
import com.example.ytdown.services.ObservabilityService
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.YouTubeUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.*
import javax.inject.Inject
import javax.inject.Singleton

data class DownloadResult(val exitCode: ExitCode, val outputPath: String? = null)

/** Resultado do probe de disponibilidade (par do check_availability Python). */
data class AvailabilityResult(val url: String, val available: Boolean, val reason: String?)

@Singleton
class YtDlpWrapper @Inject constructor(
    private val env: PythonEnvironment,
    private val binaryOrchestrator: BinaryOrchestrator,
    private val observabilityService: ObservabilityService,
    private val motorJs: MotorJsDaWebView,
) {
    private fun ytdown() = Python.getInstance().getModule("ytdown")

    @Volatile
    private var motorJsEntregue = false

    /**
     * Entrega ao Python, uma vez por processo, a WebView que resolve os desafios de JavaScript do yt-dlp
     * (motor_js.py). A WebView só nasce no primeiro desafio. Falhou a entrega: o yt-dlp segue no QuickJS.
     */
    private fun entregarMotorJs() {
        if (motorJsEntregue) return
        synchronized(this) {
            if (motorJsEntregue) return
            try {
                ytdown().callAttr("definir_motor_js", motorJs)
                motorJsEntregue = true
            } catch (e: Exception) {
                LocalLogger.error("Falha ao entregar o motor de JS ao Python; yt-dlp segue no QuickJS", e, "PYTHON_DOWNLOAD")
            }
        }
    }

    private fun erro(mensagem: String, e: Exception? = null, extras: Map<String, String>? = null) =
        observabilityService.trackError("YtDlpWrapper", mensagem, e, extras)

    private fun falha(mensagem: String?) = JSONObject().put("success", false).put("error", mensagem)

    /** Baixa vídeo/áudio pelo yt-dlp (Chaquopy); devolve o ExitCode e o caminho real do arquivo. */
    fun downloadVideo(
        url: VideoUrl,
        outputDir: File,
        options: DownloadOptions,
        metadata: MediaMetadata? = null,
        artworkUrl: String? = null,
        onProgress: ((Int) -> Unit)? = null,
    ): DownloadResult {
        if (Thread.currentThread().isInterrupted) {
            erro("Download cancelled before start", extras = mapOf("url" to url.value))
            return DownloadResult(ExitCode(1))
        }
        // Defesa em profundidade: URL que não é do YouTube nem chega ao yt-dlp.
        if (!YouTubeUtils.isYouTubeUrl(url.value)) {
            erro("Rejected non-YouTube URL", extras = mapOf("url" to url.value))
            return DownloadResult(ExitCode(1))
        }
        android.util.Log.d("PYTHON_DOWNLOAD", "Iniciando download: ${url.value} em ${outputDir.absolutePath}")
        return try {
            // "Artista - Titulo", sem album: "artista - album - titulo" sem filtro de sentinela gravou
            // "null - YTDown - Petra - Creed.m4a", e o parser de nome lia o lixo de volta na reimportacao.
            val cleanFileName = NomeDeArquivo.canonico(metadata?.artist?.value, metadata?.title?.value)
                .ifBlank { "Sem Titulo" }
            // %(ext)s: o yt-dlp/ffmpeg põe a extensão final e evita ".m4a.m4a".
            val outputPath = File(outputDir, "$cleanFileName.%(ext)s").absolutePath
            entregarMotorJs()
            val progressCallback = object : PythonBridge.PythonProgressCallback {
                override fun onProgress(percent: Int) { onProgress?.invoke(percent) }
            }
            val result = JSONObject(
                ytdown().callAttr(
                    "download_video",
                    url.value,
                    outputPath,
                    options.type.value,
                    options.quality,
                    binaryOrchestrator.getNativeLibDir(),
                    binaryOrchestrator.getAppFilesDir(),
                    metadata?.artist?.value,
                    metadata?.album?.value,
                    metadata?.title?.value,
                    artworkUrl,
                    options.format,
                    progressCallback,
                    options.conexoes,
                    // credencial_json: logo depois de partes (contrato com download.py).
                    options.credencial?.paraJson(),
                ).toString(),
            )
            val success = result.optBoolean("success", false)
            val filename = result.optString("filename", "").takeIf { it.isNotBlank() }
            if (success) {
                android.util.Log.d("PYTHON_DOWNLOAD", "Download concluído: $filename")
            } else {
                val error = result.optString("error", "Unknown")
                LocalLogger.error("Python retornou erro: $error", tag = "PYTHON_DOWNLOAD")
                erro("Python download failed", extras = mapOf("error" to error, "url" to url.value))
            }
            DownloadResult(ExitCode(if (success) 0 else 1), filename)
        } catch (e: Exception) {
            LocalLogger.error("Erro fatal no download: ${e.message}", e, "PYTHON_DOWNLOAD")
            erro("Fatal error during download", e, mapOf("url" to url.value))
            DownloadResult(ExitCode(1))
        }
    }

    fun fetchVideoInfo(url: String, appFilesDir: String): JSONObject {
        LocalLogger.debug("fetchVideoInfo START para: $url", tag = "YtDlpWrapper")
        if (!YouTubeUtils.isYouTubeUrl(url)) return falha("Invalid URL: only YouTube URLs are accepted")
        return try {
            val module = ytdown()
            val executor = Executors.newSingleThreadExecutor()
            val future = executor.submit<String> { module.callAttr("fetch_video_info", url, appFilesDir).toString() }
            try {
                // 5 minutos: links complexos (Mix/Rádio) demoram.
                JSONObject(future.get(300_000L, TimeUnit.MILLISECONDS))
            } catch (e: TimeoutException) {
                LocalLogger.error("fetch_video_info TIMEOUT (5 min)!", tag = "YtDlpWrapper")
                future.cancel(true)
                falha("Timeout: o YouTube demorou demais para responder.")
            } finally {
                executor.shutdown()
            }
        } catch (e: Exception) {
            LocalLogger.error("fetch_video_info EXCEPTION: ${e.message}", tag = "YtDlpWrapper")
            erro("Error fetching video info", e, mapOf("url" to url))
            falha(e.message)
        }
    }

    fun rewriteMetadata(filePath: String, title: String, artist: String?, album: String?, artworkUrl: String?): ExitCode =
        try {
            val result = JSONObject(
                ytdown().callAttr("rewrite_file_metadata", filePath, title, artist, album, artworkUrl).toString(),
            )
            if (result.optBoolean("success", false)) {
                ExitCode(0)
            } else {
                val error = result.optString("error", "Unknown")
                erro("Python metadata rewrite failed", extras = mapOf("error" to error, "filePath" to filePath))
                ExitCode(1)
            }
        } catch (e: Exception) {
            erro("Fatal error during metadata rewrite", e, mapOf("filePath" to filePath))
            ExitCode(1)
        }

    /**
     * Sonda a disponibilidade de cada URL (extract_info rápido, sem download). Resultado
     * inconclusivo volta available=true: nunca se descarta vídeo por falta de informação.
     */
    fun checkAvailability(urls: List<String>): Map<String, AvailabilityResult> {
        if (urls.isEmpty()) return emptyMap()
        val disponivel = { url: String -> AvailabilityResult(url, true, null) }
        return try {
            val result = JSONObject(
                ytdown().callAttr("check_availability", JSONArray(urls).toString(), binaryOrchestrator.getAppFilesDir())
                    .toString(),
            )
            if (!result.optBoolean("success", false)) {
                erro("Availability probe failed", extras = mapOf("error" to result.optString("error", "Unknown")))
                return urls.associateWith(disponivel)
            }
            val items = result.optJSONObject("data")?.optJSONArray("results")
            val out = (0 until (items?.length() ?: 0)).mapNotNull { i ->
                val o = items?.optJSONObject(i) ?: return@mapNotNull null
                val url = o.optString("url").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                // optString em JSONObject.NULL devolve a string "null": checa isNull antes.
                val reason = if (o.isNull("reason")) null else o.optString("reason").takeIf { it.isNotBlank() }
                url to AvailabilityResult(url, o.optBoolean("available", true), reason)
            }.toMap()
            // URL sem resposta no payload = inconclusivo = agenda.
            urls.associateWith { out[it] ?: disponivel(it) }
        } catch (e: Exception) {
            erro("Fatal error during availability probe", e)
            urls.associateWith(disponivel)
        }
    }

    fun checkUpdate(appFilesDir: String, forceRemote: Boolean = false): String =
        chamarAtualizacao("Error checking yt-dlp update") { ytdown().callAttr("check_yt_dlp_update", appFilesDir, forceRemote) }

    /** Diagnóstico do último buscar_info: cliente, tentativas, recusas e bot-check. */
    fun diagnosticoBusca(): JSONObject = try {
        JSONObject(ytdown().callAttr("diagnostico_busca").toString())
    } catch (e: Exception) {
        erro("Error fetching diagnostics", e)
        falha(e.message)
    }

    fun performUpdate(appFilesDir: String): String =
        chamarAtualizacao("Error performing yt-dlp update") { ytdown().callAttr("update_yt_dlp_if_needed", appFilesDir, true) }

    private inline fun chamarAtualizacao(mensagem: String, chamada: () -> Any): String =
        try {
            chamada().toString()
        } catch (e: Exception) {
            erro(mensagem, e)
            "Error: ${e.message}"
        }
}
