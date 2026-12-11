package com.discoteca.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.File

/**
 * Serviço que toca a música. O ExoPlayer (Media3) decodifica MP3, FLAC e WAV
 * nativamente, recebendo o arquivo ORIGINAL do servidor via HTTP.
 *
 * - Cache: o que já foi ouvido fica guardado (limite em Configurações), então
 *   ouvir de novo não baixa outra vez.
 * - Fila salva: ao reabrir o app, a fila e a posição voltam.
 * - Economia: WAKE_MODE_NETWORK só segura Wi-Fi/CPU enquanto toca; pausado por
 *   10 min, player.stop() libera decodificador, buffers e rede.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private var player: ExoPlayer? = null
    private var cache: SimpleCache? = null
    private val handler = Handler(Looper.getMainLooper())

    private val idleStop = Runnable { player?.let { if (!it.isPlaying) it.stop() } }
    private val saveQueue = Runnable { player?.let { QueueStore.save(this, it) } }

    private fun scheduleSave() {
        handler.removeCallbacks(saveQueue)
        handler.postDelayed(saveQueue, 1_000)
    }

    override fun onCreate() {
        super.onCreate()

        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(15_000)
        val dataSource: DataSource.Factory = buildCache()?.let { c ->
            CacheDataSource.Factory()
                .setCache(c)
                .setUpstreamDataSourceFactory(http)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } ?: http

        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true, // pausa em ligações/outros apps
            )
            .setHandleAudioBecomingNoisy(true) // pausa ao tirar o fone / desconectar Bluetooth
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player = p

        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                handler.removeCallbacks(idleStop)
                if (!isPlaying) {
                    handler.postDelayed(idleStop, 10 * 60 * 1000L)
                    scheduleSave()
                }
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                if (shuffleModeEnabled) shuffleFromCurrent(p)
                scheduleSave()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // Lista nova com aleatório ligado: a faixa escolhida vira a primeira
                // da ordem aleatória (senão algumas faixas seriam puladas).
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && p.shuffleModeEnabled) {
                    shuffleFromCurrent(p)
                }
                scheduleSave()
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = scheduleSave()
            override fun onRepeatModeChanged(repeatMode: Int) = scheduleSave()
        })

        // Retoma a fila salva (sem tocar; o play continua de onde parou).
        QueueStore.load(this)?.let { s ->
            p.repeatMode = s.repeat
            p.shuffleModeEnabled = s.shuffle
            p.setMediaItems(s.items, s.index, s.positionMs)
        }

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        session = MediaSession.Builder(this, p)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                // Itens vindos da tela chegam sem a URI; ela vai em requestMetadata.mediaUri.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> {
                    val resolved = mediaItems.map { item ->
                        val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
                        item.buildUpon().setUri(uri).build()
                    }.toMutableList()
                    return Futures.immediateFuture(resolved)
                }

                // Botão "play" do fone/carro com o app fechado: retoma a última fila.
                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val s = QueueStore.load(this@PlaybackService)
                        ?: return Futures.immediateFailedFuture(UnsupportedOperationException("fila vazia"))
                    return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(s.items, s.index, s.positionMs))
                }
            })
            .build()
    }

    private fun buildCache(): SimpleCache? {
        val dir = File(filesDir, "media-cache")
        val db = StandaloneDatabaseProvider(this)
        if (Prefs.clearCacheRequested(this)) {
            runCatching { SimpleCache.delete(dir, db) }
            dir.deleteRecursively()
            Prefs.setClearCacheRequested(this, false)
        }
        val mb = Prefs.cacheMb(this)
        if (mb <= 0) return null
        return runCatching { SimpleCache(dir, LeastRecentlyUsedCacheEvictor(mb * 1024L * 1024L), db) }
            .getOrNull()
            ?.also { cache = it }
    }

    private fun shuffleFromCurrent(p: ExoPlayer) {
        val n = p.mediaItemCount
        if (n < 2) return
        val cur = p.currentMediaItemIndex.coerceIn(0, n - 1)
        val order = (listOf(cur) + (0 until n).filter { it != cur }.shuffled()).toIntArray()
        p.setShuffleOrder(DefaultShuffleOrder(order, System.nanoTime()))
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    // App removido dos recentes: se não estiver tocando, encerra tudo.
    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = player
        p?.let { QueueStore.save(this, it) }
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player?.let { QueueStore.save(this, it) }
        session?.release()
        player?.release()
        cache?.release()
        session = null
        player = null
        cache = null
        super.onDestroy()
    }
}
