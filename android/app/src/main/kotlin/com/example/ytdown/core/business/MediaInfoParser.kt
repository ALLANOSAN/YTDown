package com.example.ytdown.core.business

import com.example.ytdown.core.domain.MediaTitle
import com.example.ytdown.core.domain.VideoInfoJson
import com.example.ytdown.core.domain.VideoPreviewItem
import com.example.ytdown.core.domain.VideoUrl
import com.example.ytdown.utils.MetadataUtils
import org.json.JSONObject

/** Parser das informações de vídeo do yt-dlp, com fallback de thumbnail. */
class MediaInfoParser {

    fun parseEntries(json: VideoInfoJson): List<VideoPreviewItem> {
        val data = JSONObject(json.value).optJSONObject("data") ?: return emptyList()
        val entries = data.optJSONArray("entries") ?: return listOf(extractPreview(data))
        // Playlist sem thumbnail usa a do primeiro item.
        val playlistThumbnail = data.optString("thumbnail").takeIf { it.isNotBlank() }
            ?: entries.takeIf { it.length() > 0 }?.getJSONObject(0)?.optString("thumbnail")?.takeIf { it.isNotBlank() }
        // Ordena pela posição REAL da playlist (playlist_index), seja qual for a ordem de `entries`;
        // sem índice (vídeo único), desempata pela posição no array.
        return (0 until entries.length())
            .map { i ->
                val item = extractPreview(entries.getJSONObject(i))
                i to if (item.thumbnail == null) item.copy(thumbnail = playlistThumbnail) else item
            }
            .sortedBy { (pos, item) -> item.playlistIndex ?: pos }
            .map { it.second }
    }

    private fun extractPreview(obj: JSONObject): VideoPreviewItem {
        // O yt-dlp põe a posição em `playlist_index` (às vezes `playlist_autonumber`).
        val playlistIndex = listOf("playlist_index", "playlist_autonumber")
            .firstNotNullOfOrNull { (obj.opt(it) as? Number)?.toInt()?.takeIf { n -> n > 0 } }
        return VideoPreviewItem(
            id = obj.optString("id", System.currentTimeMillis().toString()),
            title = MediaTitle(
                obj.optString("title").ifBlank { "Sem título" }
                    .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), "_")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(120),
            ),
            url = VideoUrl(obj.optString("webpage_url", obj.optString("url", ""))),
            thumbnail = obj.optString("thumbnail").takeIf { it.isNotBlank() },
            duration = obj.optLong("duration", 0),
            playlistIndex = playlistIndex,
        )
    }

    fun guessArtistFromTitle(title: String): String? = MetadataUtils.guessArtistFromTitle(title)

    fun guessAlbumFromTitle(title: String): String? = MetadataUtils.guessAlbumFromTitle(title)
}
