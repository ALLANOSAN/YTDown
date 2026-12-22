package com.example.ytdown.core.audio

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.example.ytdown.core.domain.DownloadItemEntity
import java.io.File

/**
 * A musica no formato do Media3 (notificacao, tela de bloqueio, Bluetooth).
 * Usada pelo PlaybackController e pelo BassMediaSessionAdapter, que tinham
 * cada um uma copia identica desta conversao.
 */
internal fun DownloadItemEntity.paraMediaItem(): MediaItem {
    val metadados = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
    albumArtPath?.let { path ->
        runCatching {
            val uri = if (path.startsWith("http") || path.startsWith("content://")) Uri.parse(path) else Uri.fromFile(File(path))
            metadados.setArtworkUri(uri)
        }
    }
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(outputPath)
        .setMediaMetadata(metadados.build())
        .build()
}
