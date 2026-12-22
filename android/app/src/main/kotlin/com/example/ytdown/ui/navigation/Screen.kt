package com.example.ytdown.ui.navigation

import android.net.Uri

sealed class Screen(val route: String) {
    object Home : Screen("home")
    object Downloads : Screen("downloads")
    object Library : Screen("library")
    object Browser : Screen("browser")
    object Player : Screen("player")
    object PlaylistSelection : Screen("playlist_selection")
    object Settings : Screen("settings")
    object Equalizer : Screen("equalizer")
    object Diagnostics : Screen("diagnostics")
    object PlaylistDetail : Screen("playlist_detail/{playlistId}") {
        // Escapado: "/" ("Big City Nights / Holiday") partia a rota em dois segmentos.
        // O literal "null" não chega aqui: AgrupamentoDaBiblioteca.chave já o troca por "Desconhecido".
        fun createRoute(id: String) = "playlist_detail/${Uri.encode(id)}"
    }
    object PlaylistById : Screen("playlist_by_id/{playlistId}") {
        fun createRoute(id: String) = "playlist_by_id/$id"
    }
}
