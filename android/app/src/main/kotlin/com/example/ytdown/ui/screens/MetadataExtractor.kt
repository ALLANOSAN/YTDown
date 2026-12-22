package com.example.ytdown.core.metadata

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

data class AudioMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long
)

class MetadataExtractor @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    fun extract(audioPath: String): AudioMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            if (audioPath.startsWith("content://")) {
                retriever.setDataSource(context, Uri.parse(audioPath))
            } else {
                retriever.setDataSource(audioPath)
            }
            fun ler(chave: Int) = retriever.extractMetadata(chave) ?: "Unknown"
            AudioMetadata(
                title = ler(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = ler(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = ler(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            )
        } catch (e: Exception) {
            AudioMetadata("Unknown", "Unknown", "Unknown", 0L)
        } finally {
            retriever.release()
        }
    }
}
