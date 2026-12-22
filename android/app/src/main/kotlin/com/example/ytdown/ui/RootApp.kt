package com.example.ytdown.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ytdown.ui.components.MiniPlayer
import com.example.ytdown.ui.navigation.MainNavigation
import com.example.ytdown.ui.navigation.Screen
import com.example.ytdown.ui.theme.TextSecondary
import com.example.ytdown.ui.theme.YTDownPurple
// Ordem das abas da barra inferior
private val abas = listOf(
    Triple("Buscar", Screen.Home.route, Icons.Filled.Search),
    Triple("Downloads", Screen.Downloads.route, Icons.Filled.Folder),
    Triple("Biblioteca", Screen.Library.route, Icons.Filled.MusicNote),
    Triple("Navegador", Screen.Browser.route, Icons.Filled.Explore),
)

@Composable
fun RootApp(viewModel: DownloadViewModel, modifier: Modifier = Modifier) {
    val navController = rememberNavController()
    val playbackViewModel: PlaybackViewModel = hiltViewModel()
    val systemViewModel: SystemViewModel = hiltViewModel()
    val currentRoute = navController.currentBackStackEntryAsState().value?.destination?.route

    Scaffold(
        modifier = modifier.fillMaxSize(),
        bottomBar = {
            // Player e equalizador usam a tela toda: sem mini player nem barra inferior
            if (currentRoute != Screen.Player.route && currentRoute != Screen.Equalizer.route) {
                Column {
                    MiniPlayer(viewModel = playbackViewModel, onClick = { navController.navigate(Screen.Player.route) })
                    RootBottomNavigation(currentRoute) { route ->
                        if (currentRoute != route) {
                            navController.navigate(route) {
                                popUpTo(navController.graph.startDestinationId) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    }
                }
            }
        },
        containerColor = Color.Black,
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            MainNavigation(
                navController = navController,
                viewModel = viewModel,
                playbackViewModel = playbackViewModel,
                systemViewModel = systemViewModel,
            )
        }
    }
}

@Composable
private fun RootBottomNavigation(currentRoute: String?, onNavigate: (String) -> Unit) {
    NavigationBar(containerColor = Color.Black, tonalElevation = 0.dp) {
        abas.forEach { (label, route, icon) ->
            NavigationBarItem(
                selected = currentRoute == route,
                onClick = { onNavigate(route) },
                icon = { Icon(icon, contentDescription = label) },
                label = { Text(label, fontSize = 10.sp) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = YTDownPurple,
                    selectedTextColor = YTDownPurple,
                    indicatorColor = Color.Transparent,
                    unselectedIconColor = TextSecondary,
                    unselectedTextColor = TextSecondary,
                ),
            )
        }
    }
}
