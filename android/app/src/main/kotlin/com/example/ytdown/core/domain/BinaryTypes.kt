package com.example.ytdown.core.domain

@JvmInline
value class VideoInfoJson(val value: String)

@JvmInline
value class VideoUrl(val value: String)

@JvmInline
value class FilePath(val value: String)

@JvmInline
value class MimeType(val value: String)

@JvmInline
value class MediaTitle(val value: String)

@JvmInline
value class ArtistName(val value: String)

@JvmInline
value class AlbumName(val value: String)

data class MediaMetadata(
    val title: MediaTitle,
    /** null = "não mexe a tag"; "" apaga (contrato do Mutagen). */
    val artist: ArtistName?,
    /** null = "não mexe a tag"; "" apaga (contrato do Mutagen). */
    val album: AlbumName?,
)

data class VideoPreviewItem(
    val id: String, // Adicionado ID para facilitar seleção
    val title: MediaTitle,
    val url: VideoUrl,
    val thumbnail: String?,
    val duration: Long,
    val isSelected: Boolean = true, // Para seleção em playlists
    /** Posição na playlist conforme o yt-dlp (playlist_index). Nulo p/ vídeo único. */
    val playlistIndex: Int? = null
)

data class DownloadOptions(
    val type: DownloadType,
    val format: String, // Ex: "mp3", "mp4"
    val quality: String, // Ex: "192", "1080p"
    val conexoes: Int = 4, // por arquivo (PreferenciasDeDownload); 1 = download normal do yt-dlp
    // PO token do BotGuard; null = o yt-dlp segue sozinho. O toString dela não vaza o token.
    val credencial: com.example.ytdown.core.youtube.CredencialDoYouTube? = null,
)

enum class DownloadType(val value: String) {
    AUDIO("audio"),
    VIDEO("video")
}

@JvmInline
value class ExitCode(val value: Int) {
    fun isSuccess(): Boolean = value == 0
}

fun FilePath.toMimeType(): MimeType {
    val ext = value.substringAfterLast('.', "").lowercase()
    val mime = android.webkit.MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(ext) ?: when (ext) {
            "opus" -> "audio/opus"
            "m4a" -> "audio/mp4"
            "flac" -> "audio/flac"
            else -> "application/octet-stream"
        }
    return MimeType(mime)
}
