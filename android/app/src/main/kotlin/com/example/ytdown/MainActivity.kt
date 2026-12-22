package com.example.ytdown

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.chaquo.python.Python
import com.example.ytdown.core.audio.PlaybackController
import com.example.ytdown.core.domain.VideoUrl
import com.example.ytdown.core.media.MusicaDeFora
import com.example.ytdown.core.metadata.MetadataExtractor
import com.example.ytdown.services.SharingIntentService
import com.example.ytdown.ui.DownloadViewModel
import com.example.ytdown.ui.RootApp
import com.example.ytdown.ui.navigation.AberturaDoPlayer
import com.example.ytdown.ui.theme.YTDownTheme
import com.example.ytdown.utils.LocalLogger
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: DownloadViewModel by viewModels()

    @Inject
    lateinit var sharingIntentService: SharingIntentService

    @Inject
    lateinit var playbackController: PlaybackController

    @Inject
    lateinit var metadataExtractor: MetadataExtractor

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        LocalLogger.debug("Permissão de notificação concedida: $isGranted", tag = "MainActivity")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PythonBridge.initializePython(this)
        diagnosticarPython()
        setContent { YTDownTheme { RootApp(viewModel = viewModel) } }
        handleIntent(intent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Diagnóstico de inicialização no logcat: versão do Python, módulo ytdown, yt-dlp e DNS. */
    private fun diagnosticarPython() {
        fun log(msg: String) = LocalLogger.debug(msg, tag = DIAG)
        log("Iniciando Diagnóstico Técnico do Sistema")
        try {
            val py = Python.getInstance()
            log("Python Version: ${py.getModule("sys")["version"]}")
            py.getModule("ytdown")
            log("Módulo 'ytdown' carregado com sucesso.")
            try {
                // So procura, sem importar: importar aqui carregava o yt_dlp do APK antes do
                // baixado pelo runtime.py, e o app pedia atualizacao a cada abertura.
                py.getModule("importlib.util").callAttr("find_spec", "yt_dlp")
                    ?: throw IllegalStateException("find_spec devolveu None")
                log("Biblioteca 'yt-dlp' encontrada.")
            } catch (e: Exception) {
                LocalLogger.error("Biblioteca 'yt-dlp' não encontrada via import direto.", tag = DIAG)
            }
            try {
                log("Testando resolução de DNS (google.com)...")
                log("DNS OK: google.com -> ${py.getModule("socket").callAttr("gethostbyname", "google.com")}")
            } catch (e: Exception) {
                LocalLogger.error("Falha crítica de REDE/DNS no Python: ${e.message}", tag = DIAG)
            }
        } catch (e: Exception) {
            LocalLogger.error("Falha no diagnóstico de inicialização: ${e.message}", tag = DIAG)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        val dados = intent.data
        val tipo = intent.type ?: dados?.let { contentResolver.getType(it) }
        if (dados != null && MusicaDeFora.ehAudio(intent.action, tipo, dados.toString())) {
            tocarDeFora(dados)
            return
        }
        sharingIntentService.handleIntent(intent)?.let { cleanedUrl ->
            // Coloca a URL no campo E busca automaticamente
            viewModel.onUrlInputChanged(cleanedUrl)
            viewModel.fetchVideoDetails(this, VideoUrl(cleanedUrl))
        }
    }

    /**
     * "Abrir com YTDown" num arquivo de audio: toca sem copiar nem por na biblioteca. A
     * permissao de leitura concedida vale para o app inteiro enquanto esta tela existir.
     */
    private fun tocarDeFora(uri: Uri) {
        lifecycleScope.launch {
            val musica = withContext(Dispatchers.IO) {
                val nome = runCatching {
                    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                }.getOrNull()
                val tags = metadataExtractor.extract(uri.toString())
                MusicaDeFora.de(uri.toString(), nome, tags.title, tags.artist, tags.album)
            }
            playbackController.playPlaylist(listOf(musica), 0)
            AberturaDoPlayer.pedir()
        }
    }

    private companion object {
        const val DIAG = "CHAQUOPY_DEBUG"
    }
}
