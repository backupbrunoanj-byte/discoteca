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
    val duration: Double,
    val hasCover: Boolean,
)

data class Artist(
    val id: String,
    val name: String,
    val albumCount: Int,
    val trackCount: Int,
    val coverAlbumId: String,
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

data class ArtistDetail(val artist: Artist, val albums: List<Album>, val tracks: List<Track>)
data class SearchResult(val artists: List<Artist>, val albums: List<Album>, val tracks: List<Track>)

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

    suspend fun albums(): List<Album> = JSONArray(get("/api/albums")).mapObj { parseAlbum(it) }

    suspend fun albumTracks(albumId: String): List<Track> =
        JSONObject(get("/api/albums/$albumId")).getJSONArray("tracks").mapObj { parseTrack(it) }

    suspend fun artists(): List<Artist> = JSONArray(get("/api/artists")).mapObj { parseArtist(it) }

    suspend fun artist(id: String): ArtistDetail {
        val o = JSONObject(get("/api/artists/$id"))
        return ArtistDetail(
            artist = parseArtist(o.getJSONObject("artist")),
            albums = o.optJSONArray("albums").mapObj { parseAlbum(it) },
            tracks = o.optJSONArray("tracks").mapObj { parseTrack(it) },
        )
    }

    suspend fun search(q: String): SearchResult {
        val o = JSONObject(get("/api/search?q=" + URLEncoder.encode(q, "UTF-8")))
        return SearchResult(
            artists = o.optJSONArray("artists").mapObj { parseArtist(it) },
            albums = o.optJSONArray("albums").mapObj { parseAlbum(it) },
            tracks = o.optJSONArray("tracks").mapObj { parseTrack(it) },
        )
    }

    private fun <T> JSONArray?.mapObj(f: (JSONObject) -> T): List<T> =
        if (this == null) emptyList() else List(length()) { f(getJSONObject(it)) }

    private fun parseAlbum(o: JSONObject) = Album(
        id = o.getString("id"),
        name = o.optString("name"),
        artist = o.optString("artist"),
        year = o.optString("year"),
        trackCount = o.optInt("trackCount"),
        duration = o.optDouble("duration", 0.0),
        hasCover = o.optBoolean("hasCover"),
    )

    private fun parseArtist(o: JSONObject) = Artist(
        id = o.getString("id"),
        name = o.optString("name"),
        albumCount = o.optInt("albumCount"),
        trackCount = o.optInt("trackCount"),
        coverAlbumId = o.optString("coverAlbumId"),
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

    /** Tamanho máximo do cache de músicas, em MB (0 = desligado). */
    fun cacheMb(c: Context): Int = sp(c).getInt("cacheMb", 1024)
    fun setCacheMb(c: Context, mb: Int) = sp(c).edit().putInt("cacheMb", mb).apply()

    /** Pedido para apagar o cache na próxima vez que o serviço iniciar. */
    fun clearCacheRequested(c: Context): Boolean = sp(c).getBoolean("clearCache", false)
    fun setClearCacheRequested(c: Context, v: Boolean) = sp(c).edit().putBoolean("clearCache", v).apply()
}
