package com.example.ytdown

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.example.ytdown.services.SharingIntentService
import com.example.ytdown.ui.DownloadViewModel
import com.example.ytdown.ui.RootApp
import com.example.ytdown.ui.theme.YTDownTheme
import com.example.ytdown.ui.theme.YTDownPurple
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

import android.Manifest
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import com.example.ytdown.utils.LocalLogger
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: DownloadViewModel by viewModels()
    
    @Inject
    lateinit var sharingIntentService: SharingIntentService

    @Inject
    lateinit var playbackController: com.example.ytdown.core.audio.PlaybackController

    @Inject
    lateinit var metadataExtractor: com.example.ytdown.core.metadata.MetadataExtractor
    
    private var isRuntimeReady by mutableStateOf(false)

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        android.util.Log.d("MainActivity", "Permissão de notificação concedida: $isGranted")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // ✅ DIAGNÓSTICO DE INICIALIZAÇÃO (CHAQUOPY_DEBUG)
        android.util.Log.d("CHAQUOPY_DEBUG", "--------------------------------------------------")
        android.util.Log.d("CHAQUOPY_DEBUG", "🔍 Iniciando Diagnóstico Técnico do Sistema")
        
        PythonBridge.initializePython(this)
        
        try {
            val py = com.chaquo.python.Python.getInstance()
            val sys = py.getModule("sys")
            android.util.Log.d("CHAQUOPY_DEBUG", "✅ Python Version: ${sys["version"]}")
            
            val ytdown = py.getModule("ytdown")
            android.util.Log.d("CHAQUOPY_DEBUG", "✅ Módulo 'ytdown' carregado com sucesso.")
            
            // 1. Verifica se o yt-dlp está acessível
            try {
                // So procura, sem importar: importar aqui carregava o yt_dlp do
                // APK antes do baixado pelo runtime.py, e o app passava a se
                // dizer da versao velha e a pedir atualizacao a cada abertura.
                val spec = py.getModule("importlib.util").callAttr("find_spec", "yt_dlp")
                if (spec == null) throw IllegalStateException("find_spec devolveu None")
                android.util.Log.d("CHAQUOPY_DEBUG", "✅ Biblioteca 'yt-dlp' encontrada.")
            } catch (e: Exception) {
                LocalLogger.error("⚠️ Biblioteca 'yt-dlp' não encontrada via import direto.", tag = "CHAQUOPY_DEBUG")
            }

            // 2. Verifica conectividade básica de rede via Python
            try {
                val socket = py.getModule("socket")
                android.util.Log.d("CHAQUOPY_DEBUG", "🌐 Testando resolução de DNS (google.com)...")
                val ip = socket.callAttr("gethostbyname", "google.com").toString()
                android.util.Log.d("CHAQUOPY_DEBUG", "✅ DNS OK: google.com -> $ip")
            } catch (e: Exception) {
                LocalLogger.error("❌ Falha crítica de REDE/DNS no Python: ${e.message}", tag = "CHAQUOPY_DEBUG")
            }
            
        } catch (e: Exception) {
            LocalLogger.error("❌ Falha no diagnóstico de inicialização: ${e.message}", tag = "CHAQUOPY_DEBUG")
        }
        android.util.Log.d("CHAQUOPY_DEBUG", "--------------------------------------------------")

        isRuntimeReady = true

        setContent {
            YTDownTheme {
                if (isRuntimeReady) {
                    RootApp(viewModel = viewModel)
                } else {
                    LoadingScreen()
                }
            }
        }

        handleIntent(intent)
        checkAndRequestPermissions()
    }


    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        val dados = intent.data
        val tipo = intent.type ?: dados?.let { contentResolver.getType(it) }
        if (dados != null && com.example.ytdown.core.media.MusicaDeFora.ehAudio(intent.action, tipo, dados.toString())) {
            tocarDeFora(dados)
            return
        }
        sharingIntentService.handleIntent(intent)?.let { cleanedUrl ->
            // Coloca a URL no campo E busca automaticamente
            viewModel.onUrlInputChanged(cleanedUrl)
            viewModel.fetchVideoDetails(this, com.example.ytdown.core.domain.VideoUrl(cleanedUrl))
        }
    }

    /**
     * "Abrir com YTDown" num arquivo de audio (gerenciador de arquivos,
     * WhatsApp...): toca sem copiar nem por na biblioteca. A permissao de
     * leitura que o outro app concede vale para o app inteiro enquanto esta
     * tela existir, entao o servico do player consegue abrir o arquivo.
     */
    private fun tocarDeFora(uri: android.net.Uri) {
        lifecycleScope.launch {
            val musica = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val nome = runCatching {
                    contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                }.getOrNull()
                val tags = metadataExtractor.extract(uri.toString())
                com.example.ytdown.core.media.MusicaDeFora.de(uri.toString(), nome, tags.title, tags.artist, tags.album)
            }
            playbackController.playPlaylist(listOf(musica), 0)
            com.example.ytdown.ui.navigation.AberturaDoPlayer.pedir()
        }
    }

    private fun checkAndRequestPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
fun LoadingScreen(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(color = YTDownPurple)
    }
}
