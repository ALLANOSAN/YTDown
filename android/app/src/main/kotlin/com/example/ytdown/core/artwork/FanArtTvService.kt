package com.example.ytdown.core.artwork

import com.example.ytdown.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FanArtTvService @Inject constructor() {

    private val client = OkHttpClient()

    companion object {
        // Chave do .secrets.json (git-ignored) via buildConfigField: literal no fonte ia para o git e o DEX.
        private val API_KEY = BuildConfig.FANARTTV_API_KEY
        private const val BASE_URL = "https://webservice.fanart.tv/v3"
    }

    /** GET que devolve null em resposta sem sucesso ou em qualquer exceção. */
    private suspend fun <T> get(url: String, ler: (Response) -> T?): T? = withContext(Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use { if (it.isSuccessful) ler(it) else null }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /** URL da foto do artista com mais likes. */
    suspend fun fetchArtistImageUrl(musicBrainzId: String): String? =
        get("$BASE_URL/music/$musicBrainzId?api_key=$API_KEY") { response ->
            val artists = JSONObject(response.body?.string() ?: return@get null).optJSONArray("artistthumb")
                ?: return@get null
            (0 until artists.length()).map { artists.getJSONObject(it) }
                .maxByOrNull { it.optString("likes", "0").toIntOrNull() ?: 0 }
                ?.optString("url")
        }

    suspend fun downloadArtistImage(artistId: String): ByteArray? {
        val imageUrl = fetchArtistImageUrl(artistId) ?: return null
        return get(imageUrl) { it.body?.bytes() }
    }
}
