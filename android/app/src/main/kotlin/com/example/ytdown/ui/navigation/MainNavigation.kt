package com.example.ytdown.ui.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.example.ytdown.core.audio.EqualizerViewModel
import com.example.ytdown.ui.DownloadViewModel
import com.example.ytdown.ui.LibraryViewModel
import com.example.ytdown.ui.PlaybackViewModel
import com.example.ytdown.ui.SystemViewModel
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
                onNavigateToPlaylistSelection = { navController.navigate(Screen.PlaylistSelection.route) },
                onNavigateToSettings = { navController.navigate(Screen.Settings.route) }
            )
        }
        composable(Screen.Downloads.route) {
            DownloadListScreen(
                viewModel = viewModel,
                playbackViewModel = playbackViewModel,
                onNavigateToBrowser = { navController.navigate(Screen.Browser.route) },
                onNavigateToPlayer = { navController.navigate(Screen.Player.route) }
            )
        }
        composable(Screen.Library.route) {
            LibraryScreen(
                viewModel = viewModel,
                systemViewModel = systemViewModel,
                playbackViewModel = playbackViewModel,
                libraryViewModel = hiltViewModel<LibraryViewModel>(),
                onNavigateToPlayer = { navController.navigate(Screen.Player.route) },
                onNavigateToDetail = { id -> navController.navigate(Screen.PlaylistDetail.createRoute(id)) },
                onNavigateToPlaylist = { id -> navController.navigate(Screen.PlaylistById.createRoute(id)) }
            )
        }
        composable(Screen.Browser.route) {
            val context = LocalContext.current
            BrowserScreen(navegador = navegador, onUrlRequest = { videoUrl ->
                viewModel.onUrlInputChanged(videoUrl.value)
                viewModel.fetchVideoDetails(context, videoUrl)
                navController.navigate(Screen.Home.route)
            })
        }
        composable(Screen.Player.route) {
            PlayerFullScreen(
                viewModel = playbackViewModel,
                onClose = { navController.popBackStack() },
                onNavigateToEqualizer = { navController.navigate(Screen.Equalizer.route) }
            )
        }
        composable(Screen.PlaylistSelection.route) {
            PlaylistSelectionScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() },
                onFinish = { navController.navigate(Screen.Downloads.route) }
            )
        }
        composable(Screen.Settings.route) {
            SettingsScreen(
                viewModel = systemViewModel,
                onBack = { navController.popBackStack() },
                onNavigateToDiagnostics = { navController.navigate(Screen.Diagnostics.route) },
                onNavigateToEqualizer = { navController.navigate(Screen.Equalizer.route) }
            )
        }
        composable(Screen.Equalizer.route) {
            EqualizerScreen(viewModel = hiltViewModel<EqualizerViewModel>(), onBack = { navController.popBackStack() })
        }
        composable(Screen.Diagnostics.route) {
            DownloadDiagnosticsScreen(onBack = { navController.popBackStack() })
        }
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
                    onNavigateToPlayer = { navController.navigate(Screen.Player.route) },
                    onBack = { navController.popBackStack() },
                    isPlaylistId = isPlaylistId,
                )
            }
        }
    }
}
