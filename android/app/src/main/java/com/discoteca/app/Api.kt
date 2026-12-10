package com.discoteca.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Cliente HTTP mínimo: HttpURLConnection + org.json já vêm no Android,
// então não precisamos de Retrofit/OkHttp/Gson (APK menor).

data class Album(
    val id: String,
    val name: String,
    val artist: String,
    val year: String,
    val trackCount: Int,
    val hasCover: Boolean,
)

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String,
    val track: Int,
    val duration: Double,
    val format: String,
    val size: Long,
)

class Api(server: String, private val token: String) {

    private val base: String = server.trim().trimEnd('/').let {
        if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it"
    }

    fun url(path: String): String {
        if (token.isEmpty()) return base + path
        val sep = if ('?' in path) "&" else "?"
        return base + path + sep + "token=" + URLEncoder.encode(token, "UTF-8")
    }

    fun streamUrl(trackId: String) = url("/api/stream/$trackId")
    fun coverUrl(albumId: String) = url("/api/cover/$albumId")

    private suspend fun get(path: String): String = withContext(Dispatchers.IO) {
        val conn = URL(url(path)).openConnection() as HttpURLConnection
        conn.connectTimeout = 5_000
        conn.readTimeout = 15_000
        try {
            when (val code = conn.responseCode) {
                in 200..299 -> conn.inputStream.bufferedReader().use { it.readText() }
                401 -> throw IOException("Token inválido")
                else -> throw IOException("Erro HTTP $code")
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Devolve (faixas, álbuns). */
    suspend fun status(): Pair<Int, Int> {
        val o = JSONObject(get("/api/status"))
        return o.optInt("tracks") to o.optInt("albums")
    }

    suspend fun albums(): List<Album> {
        val arr = JSONArray(get("/api/albums"))
        return List(arr.length()) { parseAlbum(arr.getJSONObject(it)) }
    }

    suspend fun albumTracks(albumId: String): List<Track> {
        val arr = JSONObject(get("/api/albums/$albumId")).getJSONArray("tracks")
        return List(arr.length()) { parseTrack(arr.getJSONObject(it)) }
    }

    private fun parseAlbum(o: JSONObject) = Album(
        id = o.getString("id"),
        name = o.optString("name"),
        artist = o.optString("artist"),
        year = o.optString("year"),
        trackCount = o.optInt("trackCount"),
        hasCover = o.optBoolean("hasCover"),
    )

    private fun parseTrack(o: JSONObject) = Track(
        id = o.getString("id"),
        title = o.optString("title"),
        artist = o.optString("artist"),
        album = o.optString("album"),
        albumId = o.optString("albumId"),
        track = o.optInt("track"),
        duration = o.optDouble("duration", 0.0),
        format = o.optString("format"),
        size = o.optLong("size"),
    )
}

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("discoteca", Context.MODE_PRIVATE)
    fun server(c: Context): String = sp(c).getString("server", "") ?: ""
    fun token(c: Context): String = sp(c).getString("token", "") ?: ""
    fun save(c: Context, server: String, token: String) {
        sp(c).edit().putString("server", server).putString("token", token).apply()
    }
}
