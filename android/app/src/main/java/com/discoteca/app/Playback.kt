package com.discoteca.app

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

// ---------------- itens de mídia ----------------

fun buildItem(id: String, uri: String, title: String, artist: String, album: String, artwork: String?): MediaItem {
    val u = Uri.parse(uri)
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(u)
        // A URI também vai aqui: o Media3 remove setUri() ao passar da tela para o serviço.
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(u).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(artwork?.takeIf { it.isNotEmpty() }?.let(Uri::parse))
                .build(),
        )
        .build()
}

fun Track.toMediaItem(api: Api): MediaItem =
    buildItem(id, api.streamUrl(id), title, artist, album, api.coverUrl(albumId))

// ---------------- ações (chamadas pela tela, via MediaController) ----------------

/** Toca a lista a partir de [index]. shuffle=true: modo aleatório, começando numa faixa sorteada. */
fun playTracks(c: Player?, api: Api, tracks: List<Track>, index: Int, shuffle: Boolean? = null) {
    if (c == null || tracks.isEmpty()) return
    if (shuffle != null) c.shuffleModeEnabled = shuffle
    val start = if (shuffle == true) Random.nextInt(tracks.size) else index.coerceIn(0, tracks.size - 1)
    c.setMediaItems(tracks.map { it.toMediaItem(api) }, start, 0L)
    c.prepare()
    c.play()
}

fun playNext(ctx: Context, c: Player?, api: Api, t: Track) {
    c ?: return
    if (c.mediaItemCount == 0) return playTracks(c, api, listOf(t), 0)
    c.addMediaItem(c.currentMediaItemIndex + 1, t.toMediaItem(api))
    Toast.makeText(ctx, "Vai tocar a seguir: ${t.title}", Toast.LENGTH_SHORT).show()
}

fun addToQueue(ctx: Context, c: Player?, api: Api, t: Track) {
    c ?: return
    if (c.mediaItemCount == 0) return playTracks(c, api, listOf(t), 0)
    c.addMediaItem(t.toMediaItem(api))
    Toast.makeText(ctx, "Adicionada à fila: ${t.title}", Toast.LENGTH_SHORT).show()
}

fun togglePlay(c: Player?) {
    c ?: return
    if (c.isPlaying) {
        c.pause()
        return
    }
    if (c.playbackState == Player.STATE_IDLE) c.prepare() // após reabrir o app ou parada por inatividade
    if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(0)
    c.play()
}

fun cycleRepeat(c: Player?) {
    c ?: return
    c.repeatMode = when (c.repeatMode) {
        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_OFF
    }
}

/** Índices das próximas faixas, na ordem em que vão tocar (respeita o aleatório). */
fun upcomingIndices(c: Player, limit: Int = 500): List<Int> {
    val tl = c.currentTimeline
    if (tl.isEmpty || c.currentMediaItemIndex == C.INDEX_UNSET) return emptyList()
    val out = ArrayList<Int>()
    var i = c.currentMediaItemIndex
    while (out.size < limit) {
        i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
        if (i == C.INDEX_UNSET) break
        out += i
    }
    return out
}

fun clearUpcoming(c: Player?) {
    c ?: return
    upcomingIndices(c, Int.MAX_VALUE).sortedDescending().forEach { c.removeMediaItem(it) }
}

// ---------------- fila salva (retomar ao reabrir) ----------------

object QueueStore {
    data class Saved(val items: List<MediaItem>, val index: Int, val positionMs: Long, val shuffle: Boolean, val repeat: Int)

    private fun file(c: Context) = File(c.filesDir, "queue.json")

    fun save(c: Context, p: Player) {
        val arr = JSONArray()
        for (i in 0 until p.mediaItemCount) {
            val m = p.getMediaItemAt(i)
            val md = m.mediaMetadata
            val uri = m.localConfiguration?.uri ?: m.requestMetadata.mediaUri
            arr.put(
                JSONObject()
                    .put("id", m.mediaId)
                    .put("uri", uri?.toString() ?: "")
                    .put("title", md.title?.toString() ?: "")
                    .put("artist", md.artist?.toString() ?: "")
                    .put("album", md.albumTitle?.toString() ?: "")
                    .put("art", md.artworkUri?.toString() ?: ""),
            )
        }
        val o = JSONObject()
            .put("items", arr)
            .put("index", p.currentMediaItemIndex)
            .put("pos", p.currentPosition)
            .put("shuffle", p.shuffleModeEnabled)
            .put("repeat", p.repeatMode)
        runCatching { file(c).writeText(o.toString()) }
    }

    fun load(c: Context): Saved? = runCatching {
        val o = JSONObject(file(c).readText())
        val arr = o.getJSONArray("items")
        val items = List(arr.length()) { i ->
            val j = arr.getJSONObject(i)
            buildItem(j.getString("id"), j.getString("uri"), j.optString("title"), j.optString("artist"), j.optString("album"), j.optString("art"))
        }.filter { !it.localConfiguration?.uri?.toString().isNullOrEmpty() }
        if (items.isEmpty()) return null
        Saved(
            items = items,
            index = o.optInt("index").coerceIn(0, items.size - 1),
            positionMs = o.optLong("pos").coerceAtLeast(0),
            shuffle = o.optBoolean("shuffle"),
            repeat = o.optInt("repeat"),
        )
    }.getOrNull()
}
