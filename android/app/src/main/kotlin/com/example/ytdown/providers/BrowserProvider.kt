package com.example.ytdown.providers

import com.example.ytdown.utils.YouTubeUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class BrowserState(
    val currentUrl: String = "https://m.youtube.com",
    val isYoutube: Boolean = true,
    val isLoading: Boolean = false,
    val progress: Double = 0.0,
    val isInitialLoad: Boolean = true,
)

class BrowserProvider {
    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state.asStateFlow()

    /** Troca a URL sem mexer em isInitialLoad. */
    fun setUrl(url: String) = _state.update {
        it.copy(currentUrl = url, isYoutube = YouTubeUtils.isYouTubeUrl(url), progress = 0.0)
    }

    fun setLoading(isLoading: Boolean) = _state.update { it.copy(isLoading = isLoading) }

    fun setProgress(progress: Double) = _state.update { it.copy(progress = progress) }

    fun setInitialLoad(isInitialLoad: Boolean) = _state.update { it.copy(isInitialLoad = isInitialLoad) }

    fun reset() {
        _state.value = BrowserState()
    }
}

val browserProvider = BrowserProvider()
