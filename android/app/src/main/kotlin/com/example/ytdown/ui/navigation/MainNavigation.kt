package com.example.ytdown.ui.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.*
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.example.ytdown.core.audio.EqualizerViewModel
import com.example.ytdown.ui.*
import com.example.ytdown.ui.screens.*

@Composable
fun MainNavigation(
    navController: NavHostController,
    viewModel: DownloadViewModel,
    playbackViewModel: PlaybackViewModel,
    systemViewModel: SystemViewModel
) {
    // Vive enquanto a Activity vive: trocar de aba não pode apagar a página nem o histórico
    val navegador = rememberNavegadorRetido()
    val irPara = { rota: String -> navController.navigate(rota) }
    val voltar: () -> Unit = { navController.popBackStack() }
    val abrirPlayer = { irPara(Screen.Player.route) }
    // "Abrir com YTDown" num arquivo de audio: a musica ja comecou, mostra o player.
    LaunchedEffect(Unit) {
        AberturaDoPlayer.fluxo.collect {
            navController.navigate(Screen.Player.route) { launchSingleTop = true }
        }
    }
    NavHost(
        navController = navController,
        startDestination = Screen.Home.route,
        modifier = Modifier.fillMaxSize()
    ) {
        composable(Screen.Home.route) {
            HomeScreen(
                viewModel = viewModel,
                onNavigateToPlaylistSelection = { irPara(Screen.PlaylistSelection.route) },
                onNavigateToSettings = { irPara(Screen.Settings.route) }
            )
        }
        composable(Screen.Downloads.route) {
            DownloadListScreen(
                viewModel = viewModel,
                playbackViewModel = playbackViewModel,
                onNavigateToBrowser = { irPara(Screen.Browser.route) },
                onNavigateToPlayer = abrirPlayer
            )
        }
        composable(Screen.Library.route) {
            LibraryScreen(
                viewModel = viewModel,
                systemViewModel = systemViewModel,
                playbackViewModel = playbackViewModel,
                libraryViewModel = hiltViewModel<LibraryViewModel>(),
                onNavigateToPlayer = abrirPlayer,
                onNavigateToDetail = { id -> irPara(Screen.PlaylistDetail.createRoute(id)) },
                onNavigateToPlaylist = { id -> irPara(Screen.PlaylistById.createRoute(id)) }
            )
        }
        composable(Screen.Browser.route) {
            val context = LocalContext.current
            BrowserScreen(navegador = navegador, onUrlRequest = { videoUrl ->
                viewModel.onUrlInputChanged(videoUrl.value)
                viewModel.fetchVideoDetails(context, videoUrl)
                irPara(Screen.Home.route)
            })
        }
        composable(Screen.Player.route) {
            PlayerFullScreen(viewModel = playbackViewModel, onClose = voltar, onNavigateToEqualizer = { irPara(Screen.Equalizer.route) })
        }
        composable(Screen.PlaylistSelection.route) {
            PlaylistSelectionScreen(viewModel = viewModel, onBack = voltar, onFinish = { irPara(Screen.Downloads.route) })
        }
        composable(Screen.Settings.route) {
            SettingsScreen(
                viewModel = systemViewModel,
                onBack = voltar,
                onNavigateToDiagnostics = { irPara(Screen.Diagnostics.route) },
                onNavigateToEqualizer = { irPara(Screen.Equalizer.route) }
            )
        }
        composable(Screen.Equalizer.route) {
            EqualizerScreen(viewModel = hiltViewModel<EqualizerViewModel>(), onBack = voltar)
        }
        composable(Screen.Diagnostics.route) { DownloadDiagnosticsScreen(onBack = voltar) }
        // Mesma tela para o grupo da biblioteca (por nome) e para a playlist criada (por id)
        listOf(Screen.PlaylistDetail to false, Screen.PlaylistById to true).forEach { (tela, isPlaylistId) ->
            composable(
                route = tela.route,
                arguments = listOf(navArgument("playlistId") { type = NavType.StringType }),
            ) { backStackEntry ->
                PlaylistDetailScreen(
                    title = backStackEntry.arguments?.getString("playlistId") ?: "",
                    viewModel = viewModel,
                    systemViewModel = systemViewModel,
                    playbackViewModel = playbackViewModel,
                    onNavigateToPlayer = abrirPlayer,
                    onBack = voltar,
                    isPlaylistId = isPlaylistId,
                )
            }
        }
    }
}
