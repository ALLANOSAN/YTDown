package com.example.ytdown.utils

object YouTubeUtils {
    // Vídeos (watch?v=), playlists (?list= ou &list=) e links curtos youtu.be, nesta ordem
    private val patterns = listOf(
        "(https?://)?(m\\.|www\\.)?youtube\\.com/watch\\?.*v=[a-zA-Z0-9_-]+.*",
        "(https?://)?(m\\.|www\\.)?youtube\\.com/(playlist|watch)\\?.*list=[a-zA-Z0-9_-]+.*",
        "(https?://)?youtu\\.be/[a-zA-Z0-9_-]+.*",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    fun extractUrl(raw: String): String? {
        val trimmed = raw.trim()
        val match = patterns.firstNotNullOfOrNull { it.find(trimmed) } ?: return null
        val url = match.value.replace(Regex("[),.!?\\s]+$"), "")
        return if (url.startsWith("http", true)) url else "https://$url"
    }

    fun isYouTubeUrl(text: String): Boolean = patterns.any { it.containsMatchIn(text) }
}
